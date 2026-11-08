package dev.msc.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;

/** 物品模型挂载：每种挂点的旋转/位移/缩放，持久化到 ~/.msc/item-mount.properties。 */
public final class ItemMountSettings {
    public enum Mount {
        HEAD("head"), BODY("body"), LEFT_HAND("leftHand"), RIGHT_HAND("rightHand"),
        LEG("leg"), FOOT("foot");

        public final String key;

        Mount(String key) {
            this.key = key;
        }
    }

    public record Pose(float rx, float ry, float rz, float tx, float ty, float tz, float scale) {
        public Pose withRotation(float x, float y, float z) {
            return new Pose(x, y, z, tx, ty, tz, scale);
        }

        public Pose withTranslation(float x, float y, float z) {
            return new Pose(rx, ry, rz, x, y, z, scale);
        }
    }

    private static final ItemMountSettings SHARED = load();
    private final Map<Mount, Pose> poses = new EnumMap<>(Mount.class);
    private String itemPath = "textures/item/iron_sword.png";

    private ItemMountSettings() {
        poses.put(Mount.RIGHT_HAND, new Pose(0f, -90f, 55f, 1.13f, 3.2f, 1.13f, 0.9f));
        poses.put(Mount.LEFT_HAND, new Pose(0f, 90f, -55f, -1.13f, 3.2f, 1.13f, 0.9f));
        for (Mount mount : Mount.values()) {
            poses.putIfAbsent(mount, new Pose(0f, 0f, 0f, 0f, 0f, 0f, 0.9f));
        }
    }

    public static ItemMountSettings shared() {
        return SHARED;
    }

    public Pose pose(Mount mount) {
        return poses.getOrDefault(mount, poses.get(Mount.RIGHT_HAND));
    }

    public void setPose(Mount mount, Pose pose) {
        poses.put(mount, pose);
        save();
    }

    public String itemPath() {
        return itemPath;
    }

    public void setItemPath(String path) {
        itemPath = path;
        save();
    }

    private static ItemMountSettings load() {
        ItemMountSettings settings = new ItemMountSettings();
        Path file = file();
        if (!Files.isRegularFile(file)) {
            return settings;
        }
        Properties properties = new Properties();
        try (var in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException ignored) {
            return settings;
        }
        settings.itemPath = properties.getProperty("item", settings.itemPath);
        for (Mount mount : Mount.values()) {
            String prefix = "mount." + mount.key + ".";
            try {
                settings.poses.put(mount, new Pose(
                        Float.parseFloat(properties.getProperty(prefix + "rx", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "ry", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "rz", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "tx", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "ty", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "tz", "0")),
                        Float.parseFloat(properties.getProperty(prefix + "scale", "0.9"))));
            } catch (NumberFormatException ignored) {
                // 坏值保留默认
            }
        }
        return settings;
    }

    private void save() {
        Properties properties = new Properties();
        properties.setProperty("item", itemPath);
        for (Map.Entry<Mount, Pose> entry : poses.entrySet()) {
            String prefix = "mount." + entry.getKey().key + ".";
            Pose pose = entry.getValue();
            properties.setProperty(prefix + "rx", Float.toString(pose.rx()));
            properties.setProperty(prefix + "ry", Float.toString(pose.ry()));
            properties.setProperty(prefix + "rz", Float.toString(pose.rz()));
            properties.setProperty(prefix + "tx", Float.toString(pose.tx()));
            properties.setProperty(prefix + "ty", Float.toString(pose.ty()));
            properties.setProperty(prefix + "tz", Float.toString(pose.tz()));
            properties.setProperty(prefix + "scale", Float.toString(pose.scale()));
        }
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            try (var out = Files.newOutputStream(file)) {
                properties.store(out, "MSC item mount settings");
            }
        } catch (IOException ignored) {
            // 写不进去时本次会话仍生效
        }
    }

    private static Path file() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "item-mount.properties");
    }
}
