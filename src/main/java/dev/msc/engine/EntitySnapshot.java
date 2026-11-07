package dev.msc.engine;

/** 一次实体快照：目前只够画占位盒，模型/贴图之后再替换。 */
public record EntitySnapshot(int id, String type, double x, double y, double z,
                             float yaw, float width, float height, int color) {
}
