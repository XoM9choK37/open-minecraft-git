package omg.mod.track;

public record Pos(int x, int y, int z) {
    public String key() {
        return x + "," + y + "," + z;
    }
}
