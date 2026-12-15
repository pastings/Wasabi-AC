package dev.wasabi.prediction;

/** Immutable axis-aligned bounding box with Minecraft 1.8.9 collision semantics. */
public final class AABB {

    public final double minX, minY, minZ, maxX, maxY, maxZ;

    public AABB(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this.minX = Math.min(minX, maxX);
        this.minY = Math.min(minY, maxY);
        this.minZ = Math.min(minZ, maxZ);
        this.maxX = Math.max(minX, maxX);
        this.maxY = Math.max(minY, maxY);
        this.maxZ = Math.max(minZ, maxZ);
    }

    /** Player bounding box (0.6 x 1.8) at feet position. */
    public static AABB player(double x, double y, double z) {
        return new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3);
    }

    public static AABB of(double x, double y, double z, double width, double height) {
        double h = width / 2.0;
        return new AABB(x - h, y, z - h, x + h, y + height, z + h);
    }

    public AABB offset(double x, double y, double z) {
        return new AABB(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z);
    }

    /** Vanilla addCoord: extends the box in the direction of movement. */
    public AABB addCoord(double x, double y, double z) {
        double a = minX, b = minY, c = minZ, d = maxX, e = maxY, f = maxZ;
        if (x < 0) a += x; else if (x > 0) d += x;
        if (y < 0) b += y; else if (y > 0) e += y;
        if (z < 0) c += z; else if (z > 0) f += z;
        return new AABB(a, b, c, d, e, f);
    }

    public AABB expand(double x, double y, double z) {
        return new AABB(minX - x, minY - y, minZ - z, maxX + x, maxY + y, maxZ + z);
    }

    public AABB contract(double x, double y, double z) {
        return new AABB(minX + x, minY + y, minZ + z, maxX - x, maxY - y, maxZ - z);
    }

    public boolean intersects(AABB o) {
        return o.maxX > minX && o.minX < maxX && o.maxY > minY && o.minY < maxY && o.maxZ > minZ && o.minZ < maxZ;
    }

    public boolean contains(double x, double y, double z) {
        return x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ;
    }

    public double calculateXOffset(AABB other, double offsetX) {
        if (other.maxY > minY && other.minY < maxY && other.maxZ > minZ && other.minZ < maxZ) {
            if (offsetX > 0.0D && other.maxX <= minX) {
                double d1 = minX - other.maxX;
                if (d1 < offsetX) offsetX = d1;
            } else if (offsetX < 0.0D && other.minX >= maxX) {
                double d0 = maxX - other.minX;
                if (d0 > offsetX) offsetX = d0;
            }
        }
        return offsetX;
    }

    public double calculateYOffset(AABB other, double offsetY) {
        if (other.maxX > minX && other.minX < maxX && other.maxZ > minZ && other.minZ < maxZ) {
            if (offsetY > 0.0D && other.maxY <= minY) {
                double d1 = minY - other.maxY;
                if (d1 < offsetY) offsetY = d1;
            } else if (offsetY < 0.0D && other.minY >= maxY) {
                double d0 = maxY - other.minY;
                if (d0 > offsetY) offsetY = d0;
            }
        }
        return offsetY;
    }

    public double calculateZOffset(AABB other, double offsetZ) {
        if (other.maxX > minX && other.minX < maxX && other.maxY > minY && other.minY < maxY) {
            if (offsetZ > 0.0D && other.maxZ <= minZ) {
                double d1 = minZ - other.maxZ;
                if (d1 < offsetZ) offsetZ = d1;
            } else if (offsetZ < 0.0D && other.minZ >= maxZ) {
                double d0 = maxZ - other.minZ;
                if (d0 > offsetZ) offsetZ = d0;
            }
        }
        return offsetZ;
    }

    /** Distance from a point to the closest point of this box (0 if inside). */
    public double distance(double x, double y, double z) {
        double dx = Math.max(Math.max(minX - x, 0), x - maxX);
        double dy = Math.max(Math.max(minY - y, 0), y - maxY);
        double dz = Math.max(Math.max(minZ - z, 0), z - maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Ray intersection (slab method). Returns the distance along the (normalised) direction to the entry point,
     * 0 if the origin is inside, or -1 if the ray misses within maxDist.
     */
    public double rayTrace(double ox, double oy, double oz, double dx, double dy, double dz, double maxDist) {
        if (contains(ox, oy, oz)) return 0;
        double tMin = 0, tMax = maxDist;
        double[] o = {ox, oy, oz}, d = {dx, dy, dz}, mn = {minX, minY, minZ}, mx = {maxX, maxY, maxZ};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1e-9) {
                if (o[i] < mn[i] || o[i] > mx[i]) return -1;
            } else {
                double inv = 1.0 / d[i];
                double t1 = (mn[i] - o[i]) * inv, t2 = (mx[i] - o[i]) * inv;
                if (t1 > t2) {
                    double t = t1;
                    t1 = t2;
                    t2 = t;
                }
                if (t1 > tMin) tMin = t1;
                if (t2 < tMax) tMax = t2;
                if (tMin > tMax) return -1;
            }
        }
        return tMin;
    }

    public double centerX() {
        return (minX + maxX) / 2.0;
    }

    public double centerY() {
        return (minY + maxY) / 2.0;
    }

    public double centerZ() {
        return (minZ + maxZ) / 2.0;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "AABB[%.3f,%.3f,%.3f -> %.3f,%.3f,%.3f]", minX, minY, minZ, maxX, maxY, maxZ);
    }
}
