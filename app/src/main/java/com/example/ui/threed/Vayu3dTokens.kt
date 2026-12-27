package com.example.ui.threed

/**
 * Shared timing, geometry, and physics constants for Vayu's optional OpenGL ES 3.0 scenes.
 */
object Vayu3dTokens {
    // Scene 1: Foil pouch tear
    const val POUCH_GRID_COLS = 18
    const val POUCH_GRID_ROWS = 24
    const val POUCH_FLOATS_PER_VERTEX = 8 // pos(3) + normal(3) + uv(2)
    const val POUCH_TEAR_FINISH_THRESHOLD = 0.96f
    const val POUCH_HAPTIC_STEP = 0.14f
    const val POUCH_MAX_BEND_Z = 0.42f
    const val POUCH_SQUASH_FACTOR = 0.12f

    // Scene 2: Orbiting 3D app tiles
    const val ORBIT_TILE_COUNT = 8
    const val ORBIT_RADIUS_X = 1.55f
    const val ORBIT_RADIUS_Z = 0.72f
    const val ORBIT_TILE_WIDTH = 0.56f
    const val ORBIT_TILE_HEIGHT = 0.56f
    const val ORBIT_DAMPING_PER_SEC = 3.2f
    const val ORBIT_AUTO_SPIN_RAD_PER_SEC = 0.35f
    const val ORBIT_DRAG_SENSITIVITY = 0.0085f
    const val ORBIT_ATLAS_CELL_PX = 160
}
