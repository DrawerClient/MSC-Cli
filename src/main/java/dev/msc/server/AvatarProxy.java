package dev.msc.server;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

/**
 * 给其他客户端看的焦点代理实体：一个带名字的盔甲架，位置/朝向跟着焦点客户端。
 * 全部走 Bukkit API 反射，避免 MSC 编译期依赖服务端。
 */
public final class AvatarProxy {
    private final ClassLoader loader;
    private final Object server;
    private final Consumer<String> log;
    private Object entity;
    private Object world;
    private Class<?> locationClass;
    private Constructor<?> locationConstructor;

    public AvatarProxy(ClassLoader loader, Object server, Consumer<String> log) {
        this.loader = loader;
        this.server = server;
        this.log = log == null ? line -> {
        } : log;
    }

    public void spawn(String name, double x, double y, double z, float yaw, float pitch) {
        if (entity != null || loader == null) {
            return;
        }
        try {
            Class<?> bukkit = Class.forName("org.bukkit.Bukkit", true, loader);
            List<?> worlds = (List<?>) bukkit.getMethod("getWorlds").invoke(null);
            if (worlds.isEmpty()) {
                return;
            }
            world = worlds.get(0);
            locationClass = Class.forName("org.bukkit.Location", true, loader);
            locationConstructor = locationClass.getConstructor(
                    Class.forName("org.bukkit.World", true, loader),
                    double.class, double.class, double.class, float.class, float.class);
            Object location = location(x, y, z, yaw, pitch);
            Class<?> entityType = Class.forName("org.bukkit.entity.EntityType", true, loader);
            Object armorStand = Enum.valueOf((Class<Enum>) entityType, "ARMOR_STAND");
            entity = world.getClass().getMethod("spawnEntity", locationClass, entityType)
                    .invoke(world, location, armorStand);
            set("setCustomName", new Class<?>[]{String.class}, name);
            set("setCustomNameVisible", new Class<?>[]{boolean.class}, true);
            set("setGravity", new Class<?>[]{boolean.class}, false);
            set("setInvulnerable", new Class<?>[]{boolean.class}, true);
            set("setSilent", new Class<?>[]{boolean.class}, true);
            set("setPersistent", new Class<?>[]{boolean.class}, true);
            log.accept("[Avatar] 已生成代理实体 " + name + " @ " + x + "," + y + "," + z);
        } catch (Throwable failure) {
            log.accept("[Avatar] 生成失败: " + failure);
            entity = null;
        }
    }

    public void move(double x, double y, double z, float yaw, float pitch) {
        if (entity == null) {
            return;
        }
        try {
            Object location = location(x, y, z, yaw, pitch);
            entity.getClass().getMethod("teleport", locationClass).invoke(entity, location);
        } catch (Throwable failure) {
            log.accept("[Avatar] 移动失败: " + failure);
        }
    }

    public void remove() {
        if (entity == null) {
            return;
        }
        try {
            entity.getClass().getMethod("remove").invoke(entity);
        } catch (Throwable failure) {
            log.accept("[Avatar] 移除失败: " + failure);
        }
        entity = null;
    }

    public boolean spawned() {
        return entity != null;
    }

    private Object location(double x, double y, double z, float yaw, float pitch) throws Exception {
        return locationConstructor.newInstance(world, x, y, z, yaw, pitch);
    }

    private void set(String method, Class<?>[] types, Object value) {
        try {
            Method found = entity.getClass().getMethod(method, types);
            found.invoke(entity, value);
        } catch (Throwable ignored) {
            // 某个 Bukkit 版本没这方法就跳过，其余属性照设
        }
    }
}
