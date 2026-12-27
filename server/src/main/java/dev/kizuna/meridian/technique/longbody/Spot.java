package dev.kizuna.meridian.technique.longbody;

/** 世界里的一点或一个方向，单位是格；这一包不引用 Minecraft，所以自带一份。 */
public record Spot(double x, double y, double z) {
    public Spot plus(Spot other) {
        return new Spot(x + other.x, y + other.y, z + other.z);
    }

    public Spot minus(Spot other) {
        return new Spot(x - other.x, y - other.y, z - other.z);
    }

    public Spot times(double scale) {
        return new Spot(x * scale, y * scale, z * scale);
    }

    public double dot(Spot other) {
        return x * other.x + y * other.y + z * other.z;
    }

    public Spot cross(Spot other) {
        return new Spot(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x);
    }

    public double length() {
        return Math.sqrt(dot(this));
    }

    public double distanceTo(Spot other) {
        return minus(other).length();
    }

    public Spot unit() {
        double length = length();
        if (length == 0) {
            throw new IllegalArgumentException("零长度没有方向");
        }
        return times(1 / length);
    }

    public Spot towards(Spot other, double fraction) {
        return plus(other.minus(this).times(fraction));
    }
}
