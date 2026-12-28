package com.solarbiscuit.atmosphera.atmosphera.cloud;

/**
 * Where the camera will be shortly (0.25.2), so that a dome is drawn for the place it is looked at from and not for the one where it
 * was begun. A dome is on show from one to three of its drawing times after its first strip: aimed at the middle of that, a steady
 * flight leaves it as far ahead at first as behind at last, and the edges of near clouds are moved half as far.
 * <p>
 * The speed is a mean over a tenth of a second. No game objects, no allocation.
 */
final class CloudMotion {
    /** Seconds over which the speed is averaged. */
    private static final double MEAN = 0.1;
    /** Blocks in one frame that are no movement but a teleport. */
    static final double JUMP = 48.0;
    /** The farthest a dome is drawn ahead (blocks): a very fast flight would aim past the clouds it is for. */
    static final double FARTHEST = 40.0;
    /** The longest it looks ahead (seconds). */
    static final double LONGEST = 0.75;

    private final double[] at = new double[3];
    private final double[] speed = new double[3];
    private boolean known;

    /** The camera's place this frame, {@code passed} seconds after the last; true when it has jumped there. */
    boolean see(double x, double y, double z, double passed) {
        double dx = x - at[0];
        double dy = y - at[1];
        double dz = z - at[2];
        at[0] = x;
        at[1] = y;
        at[2] = z;
        boolean jumped = known && dx * dx + dy * dy + dz * dz > JUMP * JUMP;
        if (!known || jumped) {
            known = true;
            speed[0] = speed[1] = speed[2] = 0.0;
            return jumped;
        }
        if (passed > 1e-5) {
            double part = 1.0 - Math.exp(-passed / MEAN);
            speed[0] += (dx / passed - speed[0]) * part;
            speed[1] += (dy / passed - speed[1]) * part;
            speed[2] += (dz / passed - speed[2]) * part;
        }
        return false;
    }

    /** Blocks along one axis (0 x, 1 y, 2 z) from now to {@code seconds} later at this speed. */
    double ahead(int axis, double seconds) {
        double time = Math.min(LONGEST, seconds);
        double far = Math.sqrt(speed[0] * speed[0] + speed[1] * speed[1] + speed[2] * speed[2]) * time;
        // below a twentieth of a block it stands: a still camera gives the same dome to the last bit
        return far < 0.05 ? 0.0 : speed[axis] * time * Math.min(1.0, FARTHEST / far);
    }

    void forget() {
        known = false;
    }
}
