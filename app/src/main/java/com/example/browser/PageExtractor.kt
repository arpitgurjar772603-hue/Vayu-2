package com.example.browser

import com.example.core.PiiSanitizer
import org.json.JSONArray
import org.json.JSONObject

data class BrowserLink(
    val text: String,
    val url: String
)

data class BrowserSearchResult(
    val title: String,
    val url: String,
    val snippet: String
)

data class BrowserPageSnapshot(
    val title: String,
    val url: String,
    val text: String,
    val links: List<BrowserLink> = emptyList(),
    val hasPasswordField: Boolean = false,
    val hasLoginForm: Boolean = false,
    val hasPaymentField: Boolean = false
)

/**
 * Pure URL safety validator & JavaScript scripts executed via WebView.evaluateJavascript.
 * Strictly allows only http/https schemes and blocks sensitive fields.
 */
object BrowserUrlValidator {
    private val blockedSchemes = setOf(
        "file", "content", "intent", "javascript", "data", "blob",
        "android-app", "market", "tel", "smsto", "sms", "mailto"
    )

    fun isAllowedHttpUrl(raw: String?): Boolean {
        val u = raw?.trim().orEmpty()
        if (u.isEmpty()) return false
        val lower = u.lowercase()
        val schemeEnd = lower.indexOf(':')
        if (schemeEnd <= 0) return false
        val scheme = lower.substring(0, schemeEnd)
        if (scheme in blockedSchemes) return false
        if (scheme != "http" && scheme != "https") return false
        val rest = u.substring(schemeEnd + 1)
        if (!rest.startsWith("//")) return false
        val hostPart = rest.removePrefix("//").substringBefore('/').substringBefore('?').substringBefore('#')
        return hostPart.isNotBlank() && !hostPart.contains(' ')
    }

    fun normalizeUserUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return trimmed.takeIf { isAllowedHttpUrl(it) }
        }
        val schemeEnd = lower.indexOf(':')
        if (schemeEnd > 0 && lower.substring(0, schemeEnd) in blockedSchemes) {
            return null
        }
        val candidate = "https://$trimmed"
        return if (trimmed.contains('.') && !trimmed.contains(' ') && isAllowedHttpUrl(candidate)) {
            candidate
        } else null
    }
}

object PageExtractor {

    fun jsString(value: String): String = JSONObject.quote(value)

    fun readPageScript(maxChars: Int): String = """
        (function() {
          try {
            var removeSelectors = 'script,style,noscript,svg,iframe,nav,footer,[aria-hidden="true"]';
            var clone = document.body ? document.body.cloneNode(true) : null;
            if (clone) {
              clone.querySelectorAll(removeSelectors).forEach(function(n){ n.remove(); });
            }
            var rawText = clone ? (clone.innerText || clone.textContent || '') : '';
            var cleaned = rawText.replace(/\s+/g, ' ').trim().substring(0, $maxChars);
            var links = [];
            var anchors = document.querySelectorAll('a[href]');
            for (var i = 0; i < anchors.length && links.length < 15; i++) {
              var a = anchors[i];
              var href = a.href || '';
              if (href.indexOf('http://') === 0 || href.indexOf('https://') === 0) {
                var lt = (a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim().substring(0, 80);
                if (lt.length > 0) links.push({text: lt, url: href});
              }
            }
            var pw = document.querySelectorAll('input[type="password"]').length > 0;
            var payRegex = /(card|cvv|cvc|cc-number|upi|pin|routing|account.?number|expiry)/i;
            var hasPay = false;
            var inputs = document.querySelectorAll('input');
            for (var j = 0; j < inputs.length; j++) {
              var inp = inputs[j];
              var meta = (inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '') + ' ' + (inp.autocomplete || '');
              if (payRegex.test(meta)) { hasPay = true; break; }
            }
            var loginText = (document.title + ' ' + location.pathname).toLowerCase();
            var hasLogin = pw && /(sign.?in|log.?in|login|signin|auth|account)/i.test(loginText + ' ' + cleaned.substring(0, 300));
            return JSON.stringify({
              title: (document.title || '').substring(0, 140),
              url: location.href || '',
              text: cleaned,
              links: links,
              hasPasswordField: pw,
              hasLoginForm: hasLogin || pw,
              hasPaymentField: hasPay
            });
          } catch (e) {
            return JSON.stringify({title: document.title || '', url: location.href || '', text: 'ERROR:' + e.message, links: [], hasPasswordField: false, hasLoginForm: false, hasPaymentField: false});
          }
        })();
    """.trimIndent()

    fun parsePageSnapshot(rawEvalResult: String?): BrowserPageSnapshot {
        val unwrapped = unwrapJsJsonString(rawEvalResult) ?: return BrowserPageSnapshot("", "", "")
        return runCatching {
            val obj = JSONObject(unwrapped)
            val linksArr = obj.optJSONArray("links") ?: JSONArray()
            val links = buildList {
                for (i in 0 until linksArr.length()) {
                    val item = linksArr.optJSONObject(i) ?: continue
                    val u = item.optString("url", "")
                    if (BrowserUrlValidator.isAllowedHttpUrl(u)) {
                        add(BrowserLink(item.optString("text", "").take(80), u))
                    }
                }
            }
            BrowserPageSnapshot(
                title = PiiSanitizer.sanitize(obj.optString("title", "")),
                url = obj.optString("url", ""),
                text = PiiSanitizer.sanitize(obj.optString("text", "")),
                links = links,
                hasPasswordField = obj.optBoolean("hasPasswordField", false),
                hasLoginForm = obj.optBoolean("hasLoginForm", false),
                hasPaymentField = obj.optBoolean("hasPaymentField", false)
            )
        }.getOrDefault(BrowserPageSnapshot("", "", PiiSanitizer.sanitize(unwrapped)))
    }

    fun searchResultsScript(): String = """
        (function() {
          try {
            var out = [];
            var nodes = document.querySelectorAll('.result, .results_links, .web-result');
            for (var i = 0; i < nodes.length && out.length < 6; i++) {
              var n = nodes[i];
              var a = n.querySelector('.result__a, a.result-link, h2 a, a[href]');
              if (!a) continue;
              var title = (a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim();
              var url = a.href || '';
              if (url.indexOf('uddg=') > -1) {
                var m = url.match(/[?&]uddg=([^&]+)/);
                if (m && m[1]) url = decodeURIComponent(m[1]);
              }
              var sn = n.querySelector('.result__snippet, .result-snippet');
              var snippet = sn ? (sn.innerText || sn.textContent || '').replace(/\s+/g, ' ').trim() : '';
              if (title && (url.indexOf('http://') === 0 || url.indexOf('https://') === 0)) {
                out.push({title: title.substring(0, 120), url: url, snippet: snippet.substring(0, 260)});
              }
            }
            return JSON.stringify(out);
          } catch (e) {
            return '[]';
          }
        })();
    """.trimIndent()

    fun parseSearchResults(rawEvalResult: String?): List<BrowserSearchResult> {
        val unwrapped = unwrapJsJsonString(rawEvalResult) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(unwrapped)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url", "")
                    if (!BrowserUrlValidator.isAllowedHttpUrl(u)) continue
                    add(
                        BrowserSearchResult(
                            title = PiiSanitizer.sanitize(obj.optString("title", "")),
                            url = u,
                            snippet = PiiSanitizer.sanitize(obj.optString("snippet", ""))
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clickScript(selectorOrText: String): String {
        val q = jsString(selectorOrText.trim())
        return """
            (function() {
              try {
                var q = $q;
                var el = null;
                try { el = document.querySelector(q); } catch (_) {}
                if (!el) {
                  var lower = q.toLowerCase();
                  var candidates = document.querySelectorAll('a,button,input[type="submit"],input[type="button"],[role="button"],[onclick]');
                  for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    var txt = ((c.innerText || c.value || c.getAttribute('aria-label') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (txt === lower || (lower.length >= 2 && txt.indexOf(lower) !== -1)) {
                      el = c; break;
                    }
                  }
                }
                if (!el) return 'NOT_FOUND';
                el.scrollIntoView({behavior:'auto', block:'center'});
                el.click();
                return 'CLICKED:' + ((el.innerText || el.value || el.tagName) + '').replace(/\s+/g, ' ').trim().substring(0, 60);
              } catch (e) {
                return 'ERROR:' + e.message;
              }
            })();
        """.trimIndent()
    }

    fun typeScript(selectorOrText: String, value: String): String {
        val q = jsString(selectorOrText.trim())
        val v = jsString(value)
        return """
            (function() {
              try {
                var q = $q;
                var val = $v;
                var el = null;
                try { el = document.querySelector(q); } catch (_) {}
                if (!el) {
                  var lower = q.toLowerCase();
                  var inputs = document.querySelectorAll('input,textarea,[contenteditable="true"]');
                  for (var i = 0; i < inputs.length; i++) {
                    var inp = inputs[i];
                    var meta = ((inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '') + ' ' + (inp.getAttribute('aria-label') || '')).toLowerCase();
                    if (meta.indexOf(lower) !== -1 || (lower === 'search' && inp.type === 'search')) {
                      el = inp; break;
                    }
                  }
                }
                if (!el) return 'NOT_FOUND';
                var type = (el.type || '').toLowerCase();
                var secMeta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.placeholder || '') + ' ' + (el.autocomplete || '')).toLowerCase();
                if (type === 'password' || /(password|passwd|pin|upi|cvv|cvc|card|cc-number|otp|expiry)/i.test(secMeta)) {
                  return 'BLOCKED_SENSITIVE_FIELD';
                }
                el.focus();
                if (el.isContentEditable) {
                  el.innerText = val;
                } else {
                  el.value = val;
                }
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
                return 'TYPED';
              } catch (e) {
                return 'ERROR:' + e.message;
              }
            })();
        """.trimIndent()
    }

    fun submitFormScript(): String = """
        (function() {
          try {
            var active = document.activeElement;
            if (active && active.form) { active.form.submit(); return 'SUBMITTED'; }
            var btn = document.querySelector('form button[type="submit"], form input[type="submit"], button[type="submit"]');
            if (btn) { btn.click(); return 'SUBMITTED'; }
            var form = document.querySelector('form');
            if (form) { form.submit(); return 'SUBMITTED'; }
            return 'NO_FORM';
          } catch (e) {
            return 'ERROR:' + e.message;
          }
        })();
    """.trimIndent()

    fun scrollScript(direction: String, amountPx: Int): String {
        val dir = direction.lowercase().trim()
        val delta = when (dir) {
            "up" -> -amountPx
            "down" -> amountPx
            "top" -> -1000000
            "bottom" -> 1000000
            else -> amountPx
        }
        return when (dir) {
            "left" -> "(function(){ window.scrollBy(-$amountPx, 0); return window.scrollX + ',' + window.scrollY; })();"
            "right" -> "(function(){ window.scrollBy($amountPx, 0); return window.scrollX + ',' + window.scrollY; })();"
            "top" -> "(function(){ window.scrollTo(0, 0); return 'TOP'; })();"
            "bottom" -> "(function(){ window.scrollTo(0, document.body ? document.body.scrollHeight : 10000); return 'BOTTOM'; })();"
            else -> "(function(){ window.scrollBy(0, $delta); return window.scrollX + ',' + window.scrollY; })();"
        }
    }

    fun findTextScript(query: String): String {
        val q = jsString(query.trim())
        return """
            (function() {
              try {
                var found = window.find($q, false, false, true, false, false, false);
                if (found) {
                  var sel = window.getSelection();
                  if (sel && sel.rangeCount > 0) {
                    var el = sel.getRangeAt(0).startContainer.parentElement;
                    if (el) el.scrollIntoView({behavior:'auto', block:'center'});
                  }
                  return 'FOUND';
                }
                return 'NOT_FOUND';
              } catch (e) {
                return 'ERROR:' + e.message;
              }
            })();
        """.trimIndent()
    }

    fun unwrapJsJsonString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else raw
        }.getOrDefault(raw)
    }
}
