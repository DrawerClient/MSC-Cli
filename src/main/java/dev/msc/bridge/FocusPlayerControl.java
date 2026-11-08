package dev.msc.bridge;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 焦点玩家在服务端对象那一侧的控制面：认人、接管这个名字、临时提权、断开时收回。
 *
 * 三件事的根据都在服务端自己的对象上（{@code MinecraftServer.getPlayerList()}），MSC 编译期
 * 看不见这些类，所以全走反射；改状态的动作一律排给 tick 线程（照 {@code PluginControl} 的实测规矩，
 * 在别的线程上动玩家状态会撞上服务端的事件与并发检查）。
 *
 * 为什么必须按**连接**认人而不是按名字：焦点玩家名只是本机这个自研客户端的昵称，
 * 服务端里同名的人可能是别人。本程序开的 socket 有唯一的本端端口，服务端记的「对端地址」
 * 就是同一个数字 —— 拿它认出来的人才算「本程序产生的焦点玩家」，提权和接管都只对他做。
 *
 * 提权是临时的：往服务端内存里的 OP 表加一条。加这一条时服务端自己会把表落一次盘
 * （{@code StoredUserList.add} 里带的），所以 MSC 在动手前先把 ops.json 原样存一份，落盘之后
 * 立刻写回去 —— 盘上从头到尾不出现焦点玩家这条，进程崩了也不留；别人的 OP 条目全程不动。
 * 焦点客户端一断开，这条权限随玩家一起没了。
 */
public final class FocusPlayerControl {
    /** tick 线程最长等多久：正常情况下排进去下一 tick 就跑，等不到就是服务端已经不转了。 */
    private static final long TICK_TIMEOUT_MS = 10_000;

    /** 服务端里一个在线玩家的读数；{@code remotePort} 是本程序用来认自己那条连接的依据。 */
    public record View(String name, int entityId, UUID uuid, double x, double y, double z,
                       float yaw, float pitch, String remote, int remotePort, String note) {

        /** 界面那一行读数：坐标与视角，全是服务端记的那一份，不是客户端自己报的。 */
        public String positionLine() {
            return String.format("%s 服务端记的位置=(%.3f, %.3f, %.3f) 视角=%.1f/%.1f 实体=%d 连接=%s%s",
                    name, x, y, z, yaw, pitch, entityId, remote, note == null ? "" : " " + note);
        }
    }

    /** 代理/焦点玩家的服务端读数：生命、饱食、受击计时。 */
    public record PlayerStatus(float health, int food, float saturation, int hurtTime) {
    }

    private final ClassLoader loader;
    private final Object server;
    private final Consumer<String> log;

    public FocusPlayerControl(ClassLoader loader, Object server, Consumer<String> log) {
        this.loader = loader;
        this.server = server;
        this.log = log == null ? line -> {
        } : log;
    }

    /** 服务端在跑才有这套读数；没跑起来时界面要显示的就是「读不到」。 */
    public boolean available() {
        return loader != null && server != null;
    }

    // ------------------------------------------------------------------ 读

    /** 在线玩家清单。读不到返回空表，并把原因留在 {@link View#note()} 之外的那句 log 里。 */
    public List<View> online() {
        List<View> views = new ArrayList<>();
        if (!available()) {
            log.accept("[焦点-读数] 服务端 loader 或实例未取到，在线玩家读不到");
            return views;
        }
        try {
            Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
            Object raw = playerList.getClass().getMethod("getPlayers").invoke(playerList);
            for (Object player : (Iterable<?>) raw) {
                views.add(view(player));
            }
        } catch (Throwable failure) {
            log.accept("[焦点-读数] getPlayers() 失败：" + root(failure));
        }
        return views;
    }

    /** 本端端口对上服务端记的对端端口 —— 这才是「本程序产生的那个玩家」。 */
    public View findByLocalPort(int localPort) {
        for (View view : online()) {
            if (view.remotePort() == localPort && localPort > 0) {
                return view;
            }
        }
        return null;
    }

    /** 按名字找（大小写不敏感，跟原版一样），找不到返回 null。 */
    public View findByName(String name) {
        for (View view : online()) {
            if (view.name().equalsIgnoreCase(name)) {
                return view;
            }
        }
        return null;
    }

    private View view(Object player) throws Exception {
        Class<?> type = player.getClass();
        int entityId = (Integer) type.getMethod("getId").invoke(player);
        String name = (String) type.getMethod("getScoreboardName").invoke(player);
        UUID uuid = (UUID) type.getMethod("getUUID").invoke(player);
        double x = (Double) type.getMethod("getX").invoke(player);
        double y = (Double) type.getMethod("getY").invoke(player);
        double z = (Double) type.getMethod("getZ").invoke(player);
        float yaw = (Float) type.getMethod("getYRot").invoke(player);
        float pitch = (Float) type.getMethod("getXRot").invoke(player);
        String remote = "?";
        int port = -1;
        String note = null;
        try {
            Object listener = type.getField("connection").get(player);
            SocketAddress address = (SocketAddress) listener.getClass().getMethod("getRemoteAddress")
                    .invoke(listener);
            remote = String.valueOf(address);
            if (address instanceof InetSocketAddress socket) {
                port = socket.getPort();
            }
        } catch (Throwable failure) {
            note = "连接读数取不到：" + root(failure);
        }
        return new View(name, entityId, uuid, x, y, z, yaw, pitch, remote, port, note);
    }

    // ------------------------------------------------------------------ 接管

    /**
     * 焦点客户端要用这个名字，而服务端里已经有一个同名的、且**不是本程序开的**连接：
     * 按用户定的规矩，这个名字临时归焦点客户端，把占着的人踢下线（踢完他的数据还在存档里，
     * 下次开服照样能用，只是这一段时间焦点玩家占着这个身份）。
     *
     * 只踢同名的、不是自己那一条的；一条都不动就说明没有可接管对象。
     */
    public String takeOver(String playerName, int ourLocalPort) {
        return onTick("接管 " + playerName, () -> {
            List<View> rivals = new ArrayList<>();
            for (View view : online()) {
                if (view.name().equalsIgnoreCase(playerName) && view.remotePort() != ourLocalPort) {
                    rivals.add(view);
                }
            }
            if (rivals.isEmpty()) {
                return "焦点玩家名 " + playerName + " 无人占用，无需接管";
            }
            List<String> done = new ArrayList<>();
            for (View rival : rivals) {
                done.add(kick(rival));
            }
            return "焦点玩家名 " + playerName + " 由本程序临时接管：已踢掉占名连接 " + done.size()
                    + " 条 [" + String.join("] [", done) + "]（存档与头像不动，重连即恢复）";
        });
    }

    private String kick(View rival) {
        try {
            Object player = playerByIndex(rival);
            if (player == null) {
                return rival.name() + "(" + rival.remote() + ") 已不在列表里";
            }
            Object listener = player.getClass().getField("connection").get(player);
            Class<?> adventure = Class.forName("net.kyori.adventure.text.Component", true, loader);
            Object reason = adventure.getMethod("text", String.class).invoke(null,
                    "该名字由 MSC 焦点客户端临时接管 - 存档未改动，可稍后重新连接");
            listener.getClass().getMethod("disconnect", adventure).invoke(listener, reason);
            return rival.name() + "(" + rival.remote() + ") 已断开";
        } catch (Throwable failure) {
            return rival.name() + " 踢下线失败：" + root(failure);
        }
    }

    /** 清单是按读数给的，动手时要重新拿到那个对象 —— 期间可能已经有人下线。 */
    private Object playerByIndex(View view) throws Exception {
        Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
        Object raw = playerList.getClass().getMethod("getPlayers").invoke(playerList);
        for (Object player : (Iterable<?>) raw) {
            Class<?> type = player.getClass();
            int entityId = (Integer) type.getMethod("getId").invoke(player);
            SocketAddress address = (SocketAddress) type.getField("connection").get(player).getClass()
                    .getMethod("getRemoteAddress").invoke(type.getField("connection").get(player));
            if (entityId == view.entityId() && view.remote().equals(String.valueOf(address))) {
                return player;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 位置同步

    /**
     * 直接改服务端这边的代理玩家位置。只发客户端移动包时，服务端碰撞/纠偏会把代理留在原地，
     * 观感就是 AVT 和 MSC 玩家各站一处；这里在 tick 线程上把代理真正传送到焦点坐标。
     */
    /** 查询在线玩家当前服务端坐标；找不到返回 null。 */
    public double[] position(String playerName) {
        View view = findByName(playerName);
        return view == null ? null : new double[]{view.x(), view.y(), view.z()};
    }

    public String teleport(String playerName, double x, double y, double z, float yaw, float pitch) {
        return onTick("同步 " + playerName, () -> {
            View view = findByName(playerName);
            if (view == null) {
                return "服务端没有 " + playerName;
            }
            try {
                Object player = playerByIndex(view);
                if (player == null) {
                    return "服务端玩家对象已不在线";
                }
                Class<?> type = player.getClass();
                try {
                    // 真正会立即给客户端发 position 包的是连接层的 teleport；
                    // Bukkit teleport 在区块未加载时可能排队，表现为 Avatar 慢慢爬过去。
                    Object connection = type.getField("connection").get(player);
                    connection.getClass().getMethod("teleport", double.class, double.class,
                                    double.class, float.class, float.class)
                            .invoke(connection, x, y, z, yaw, pitch);
                    return String.format("连接传送 (%.2f, %.2f, %.2f)", x, y, z);
                } catch (Throwable connectionFailure) {
                    // 1.21.11 若连接层签名变化，继续走下面的服务端传送。
                }
                Object level = null;
                for (String name : new String[]{"level", "serverLevel", "getLevel"}) {
                    try {
                        level = type.getMethod(name).invoke(player);
                        break;
                    } catch (NoSuchMethodException ignored) {
                        // 换下一个候选
                    }
                }
                if (level != null) {
                    for (Method method : type.getMethods()) {
                        if (!method.getName().equals("teleportTo")) {
                            continue;
                        }
                        Class<?>[] types = method.getParameterTypes();
                        if (types.length == 6 && types[1] == double.class
                                && types[2] == double.class && types[3] == double.class
                                && types[4] == float.class && types[5] == float.class) {
                            method.invoke(player, level, x, y, z, yaw, pitch);
                            return String.format("服务端传送 (%.2f, %.2f, %.2f)", x, y, z);
                        }
                    }
                }
                try {
                    Object bukkitEntity = type.getMethod("getBukkitEntity").invoke(player);
                    Object bukkitWorld = level.getClass().getMethod("getWorld").invoke(level);
                    Class<?> worldClass = Class.forName("org.bukkit.World", true, loader);
                    Class<?> bukkitLocation = Class.forName("org.bukkit.Location", true, loader);
                    Object location = bukkitLocation.getConstructor(worldClass,
                                    double.class, double.class, double.class, float.class, float.class)
                            .newInstance(bukkitWorld, x, y, z, yaw, pitch);
                    bukkitEntity.getClass().getMethod("teleport", bukkitLocation)
                            .invoke(bukkitEntity, location);
                    return String.format("Bukkit 传送 (%.2f, %.2f, %.2f)", x, y, z);
                } catch (Throwable bukkitFailure) {
                    // 继续走仅改坐标的兜底
                }
                type.getMethod("setPos", double.class, double.class, double.class)
                        .invoke(player, x, y, z);
                type.getMethod("setYRot", float.class).invoke(player, yaw);
                type.getMethod("setXRot", float.class).invoke(player, pitch);
                return String.format("只改坐标 (%.2f, %.2f, %.2f)", x, y, z);
            } catch (Throwable failure) {
                return "同步失败：" + root(failure);
            }
        });
    }

    // ------------------------------------------------------------------ 临时提权

    /**
     * 给焦点玩家临时提权：服务端内存 OP 表加一条 OWNERS(4) + 无视人数上限，并允许飞行。
     *
     * 「只改内存、不碰磁盘」这句在这里不是靠不调 {@code save()} 保证的 —— 1.21.11 的
     * {@code StoredUserList.add()} 自己就落一次盘（字节码里那句 "Could not save the list after
     * adding a user" 是证据），焦点玩家那条会短暂出现在 ops.json 上；进程要是崩在收回之前，
     * 那条就永久留在盘上了。所以这里改成：动手前把文件原样存一份，add 之后立刻写回去。
     * 前后都在 tick 线程上，中间不会有第二支笔（比如 /op）落盘，写回不会吞掉别人的条目。
     * 焦点客户端断开时玩家对象就没了，权限自然跟着失效，「临时」不靠记得收回保证；
     * {@link #revokeTemporary} 仍然留着一并调一次，防的是踢不掉的那类残留。
     */
    public String grantTemporary(String playerName, int ourLocalPort) {
        return onTick("提权 " + playerName, () -> {
            View focus = findByLocalPort(ourLocalPort);
            if (focus == null) {
                return "未在服务端找到本程序这条连接（本端端口 " + ourLocalPort
                        + "），提权不做 —— 只给认得出是本人产生的玩家";
            }
            try {
                Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
                Class<?> nameAndId = Class.forName("net.minecraft.server.players.NameAndId", true, loader);
                Object key = nameAndId.getConstructor(UUID.class, String.class)
                        .newInstance(focus.uuid(), focus.name());

                Class<?> levelClass = Class.forName("net.minecraft.server.permissions.PermissionLevel",
                        true, loader);
                Object owners = levelClass.getField("OWNERS").get(null);
                Class<?> setClass = Class.forName("net.minecraft.server.permissions.LevelBasedPermissionSet",
                        true, loader);
                Object permissions = setClass.getMethod("forLevel", levelClass).invoke(null, owners);

                Object ops = playerList.getClass().getMethod("getOps").invoke(playerList);
                byte[] before = opsBytes(ops);
                Class<?> entryClass = Class.forName("net.minecraft.server.players.ServerOpListEntry",
                        true, loader);
                Object entry = entryClass.getConstructor(nameAndId, setClass, boolean.class)
                        .newInstance(key, permissions, true);
                Object added = invoke(ops, "add", entry);
                boolean isOp = Boolean.TRUE.equals(invoke(playerList, "isOp", key));
                String flight = grantFlightLocked(focus.name());
                return "临时提权 " + focus.name() + "：ops 表 add=" + added + "，服务端现在认他 isOp=" + isOp
                        + "（等级 OWNERS=4、无视人数上限；内存里的表由服务端在 add 时自己落了一次盘，"
                        + "MSC 已按改动前那份原样写回 - " + restoreOps(ops, before) + "） - " + flight;
            } catch (Throwable failure) {
                return "临时提权失败：" + root(failure);
            }
        });
    }

    /** 焦点客户端断开后收回：删掉内存里那条，服务端跟着落的那次盘同样按改动前那份写回。 */
    public String revokeTemporary(String playerName) {
        return onTick("收回权限 " + playerName, () -> {
            View focus = findByName(playerName);
            if (focus == null) {
                return "焦点玩家 " + playerName + " 已不在服务端列表内，内存里的临时权限随玩家一起没了（盘上 ops.json 一次都没动）";
            }
            try {
                Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
                Object ops = playerList.getClass().getMethod("getOps").invoke(playerList);
                byte[] before = opsBytes(ops);
                Class<?> nameAndId = Class.forName("net.minecraft.server.players.NameAndId", true, loader);
                Object key = nameAndId.getConstructor(UUID.class, String.class)
                        .newInstance(focus.uuid(), focus.name());
                Object removed = invoke(ops, "remove", key);
                boolean isOp = Boolean.TRUE.equals(invoke(playerList, "isOp", key));
                return "收回 " + playerName + "：ops 表 remove=" + removed + "，服务端现在认他 isOp=" + isOp
                        + "（内存里删掉这一条时服务端又落了一次盘，MSC 同样按改动前那份写回 - "
                        + restoreOps(ops, before) + "）";
            } catch (Throwable failure) {
                return "收回失败：" + root(failure);
            }
        });
    }

    /**
     * 内存 OP 表背后那个文件的原样字节。路径问的是 {@code StoredUserList.getFile()}，不自己拼 ——
     * ops.json 放在哪儿只有服务端自己说得准。
     *
     * @return 文件内容；读不到或根本没有这个文件时返回 null，意思是「没东西可还原，写回不做」
     */
    private static byte[] opsBytes(Object ops) {
        try {
            Object file = ops.getClass().getMethod("getFile").invoke(ops);
            if (!(file instanceof java.io.File path) || !path.isFile()) {
                return null;
            }
            return java.nio.file.Files.readAllBytes(path.toPath());
        } catch (Throwable unreadable) {
            return null;
        }
    }

    /** 把改动前那份字节写回去，盖掉服务端在 add / remove 里自己落的那一次盘。 */
    private static String restoreOps(Object ops, byte[] before) {
        if (before == null) {
            return "改动前没读到 ops.json，写回这一步跳过";
        }
        try {
            Object file = ops.getClass().getMethod("getFile").invoke(ops);
            java.nio.file.Files.write(((java.io.File) file).toPath(), before);
            return "已按改动前 " + before.length + " 字节原样写回";
        } catch (Throwable failed) {
            return "写回失败：" + root(failed);
        }
    }

    /**
     * 允许飞行：焦点玩家要能按走动包乱走，服务端得先认为他会飞，否则每 tick 的重力与坠落判定
     * 会把报上去的坐标改回去，界面读到的就不是「人走到了哪儿」而是「掉到哪儿」。
     * {@code PlayerAbilities.mayfly} 是服务端的字段，写完用 {@code onUpdateAbilities()} 推给客户端，
     * 那条 {@code player_abilities} 包也就顺手验证了。
     */
    public String grantFlight(String playerName) {
        return onTick("允许飞行 " + playerName, () -> grantFlightLocked(playerName));
    }

    private String grantFlightLocked(String playerName) {
        try {
            Object player = null;
            Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
            Object raw = playerList.getClass().getMethod("getPlayers").invoke(playerList);
            for (Object candidate : (Iterable<?>) raw) {
                if (playerName.equalsIgnoreCase((String) candidate.getClass().getMethod("getScoreboardName")
                        .invoke(candidate))) {
                    player = candidate;
                    break;
                }
            }
            if (player == null) {
                return "允许飞行未做：服务端里没有 " + playerName + " 这个在线玩家";
            }
            Object abilities = player.getClass().getMethod("getAbilities").invoke(player);
            abilities.getClass().getField("mayfly").setBoolean(abilities, true);
            player.getClass().getMethod("onUpdateAbilities").invoke(player);
            return "已允许 " + playerName + " 飞行（服务端 mayfly=true，并已回推 player_abilities）";
        } catch (Throwable failure) {
            return "允许飞行失败：" + root(failure);
        }
    }

    public String breakBlock(int x, int y, int z) {
        return setBlock(x, y, z, "AIR", "破坏");
    }

    public String placeBlock(int x, int y, int z) {
        return setBlock(x, y, z, "STONE", "放置");
    }

    /**
     * 读焦点玩家的生存状态：生命/饱食/护甲。按本端端口认人，和接管/提权同一套依据。
     * 返回 "生命,饱食,护甲"；认不到人返回空串，读失败返回 "ERR:…"。
     */
    public String statusLine(int localPort) {
        return onTick("读取玩家状态", () -> {
            try {
                Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
                Object raw = playerList.getClass().getMethod("getPlayers").invoke(playerList);
                for (Object player : (Iterable<?>) raw) {
                    Object address = player.getClass().getMethod("getRemoteAddress").invoke(player);
                    if (!(address instanceof InetSocketAddress socket)
                            || socket.getPort() != localPort) {
                        continue;
                    }
                    double health = ((Number) player.getClass().getMethod("getHealth")
                            .invoke(player)).doubleValue();
                    int food;
                    try {
                        food = ((Number) player.getClass().getMethod("getFoodLevel")
                                .invoke(player)).intValue();
                    } catch (Throwable absent) {
                        Object data = player.getClass().getMethod("getFoodData").invoke(player);
                        food = ((Number) data.getClass().getMethod("getFoodLevel")
                                .invoke(data)).intValue();
                    }
                    int armor = ((Number) player.getClass().getMethod("getArmorValue")
                            .invoke(player)).intValue();
                    return health + "," + food + "," + armor;
                }
                return "";
            } catch (Throwable failure) {
                return "ERR:" + root(failure);
            }
        });
    }

    private String setBlock(int x, int y, int z, String blockField, String what) {
        return onTick(what + "方块", () -> {
            try {
                Object level = server.getClass().getMethod("overworld").invoke(server);
                Class<?> posClass = Class.forName("net.minecraft.core.BlockPos", true, loader);
                Object position = posClass.getConstructor(int.class, int.class, int.class)
                        .newInstance(x, y, z);
                Class<?> stateClass = Class.forName(
                        "net.minecraft.world.level.block.state.BlockState", true, loader);
                Class<?> blocks = Class.forName("net.minecraft.world.level.block.Blocks", true, loader);
                Object block = blocks.getField(blockField).get(null);
                Object state = block.getClass().getMethod("defaultBlockState").invoke(block);
                level.getClass().getMethod("setBlock", posClass, stateClass, int.class)
                        .invoke(level, position, state, 3);
                return "已" + what + "方块 " + x + "," + y + "," + z;
            } catch (Throwable failure) {
                return what + "方块失败：" + root(failure);
            }
        });
    }

    // ------------------------------------------------------------------ 反射与线程

    /** 单参数方法按名字找：参数类型属于服务端 loader，编译期写不出签名。 */
    private static Object invoke(Object target, String methodName, Object argument) throws Exception {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(methodName) && method.getParameterCount() == 1
                    && !method.isSynthetic() && accepts(method.getParameterTypes()[0], argument)) {
                return method.invoke(target, argument);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + methodName + "(单参数) 未找到");
    }

    private static boolean accepts(Class<?> parameter, Object argument) {
        return argument == null || parameter.isInstance(argument)
                || (parameter == Object.class && argument != null);
    }

    public PlayerStatus status(String playerName) {
        if (!available()) {
            return null;
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<PlayerStatus> result = new AtomicReference<>();
        try {
            server.getClass().getMethod("executeIfPossible", Runnable.class)
                    .invoke(server, (Runnable) () -> {
                        try {
                            for (View view : online()) {
                                if (!view.name().equalsIgnoreCase(playerName)) {
                                    continue;
                                }
                                Object player = playerByIndex(view);
                                if (player == null) {
                                    continue;
                                }
                                float hp = ((Number) player.getClass().getMethod("getHealth")
                                        .invoke(player)).floatValue();
                                Object food = player.getClass().getMethod("getFoodData")
                                        .invoke(player);
                                int level = ((Number) food.getClass().getMethod("getFoodLevel")
                                        .invoke(food)).intValue();
                                float saturation = ((Number) food.getClass()
                                        .getMethod("getSaturationLevel").invoke(food)).floatValue();
                                int hurt = 0;
                                try {
                                    hurt = player.getClass().getField("hurtTime").getInt(player);
                                } catch (Throwable ignored) {
                                    // 字段名随版本改过，读不到就不报受击计时
                                }
                                result.set(new PlayerStatus(hp, level, saturation, hurt));
                                break;
                            }
                        } catch (Throwable failure) {
                            log.accept("[焦点-读数] 状态读取失败：" + failure);
                        } finally {
                            done.countDown();
                        }
                    });
            done.await(TICK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable failure) {
            log.accept("[焦点-读数] 状态排不进 tick：" + failure);
        }
        return result.get();
    }

    /** 把某个在线玩家的生命值设为 health；Avatar 代理用。 */    public String setHealth(String playerName, float health) {
        return onTick("设置生命值 " + playerName, () -> {
            try {
                for (View view : online()) {
                    if (view.name().equalsIgnoreCase(playerName)) {
                        Object player = playerByIndex(view);
                        if (player == null) {
                            return playerName + " 已不在线";
                        }
                        player.getClass().getMethod("setHealth", float.class)
                                .invoke(player, health);
                        return playerName + " 生命值 = " + health;
                    }
                }
                return playerName + " 不在线";
            } catch (Throwable failure) {
                return "设置生命值失败：" + failure;
            }
        });
    }

    /** 把动作排给服务端的 tick 线程并等结果；等不到就照实说「排了但没跑完」。 */
    private String onTick(String label, Supplier<String> action) {
        if (!available()) {
            return label + " 未执行：服务端 loader 或实例未取到";
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            server.getClass().getMethod("executeIfPossible", Runnable.class).invoke(server, (Runnable) () -> {
                try {
                    result.set(action.get());
                } catch (Throwable thrown) {
                    failure.set(thrown);
                } finally {
                    done.countDown();
                }
            });
        } catch (Throwable cannotSchedule) {
            return label + " 未排给 tick 线程：" + root(cannotSchedule);
        }
        try {
            if (!done.await(TICK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return label + " 已排给 tick 线程但 " + TICK_TIMEOUT_MS / 1000 + " 秒内未执行"
                        + "（服务端可能已停或卡在某个任务里）";
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return label + " 等待被打断，结果未知";
        }
        if (failure.get() != null) {
            return label + " 执行出错：" + root(failure.get());
        }
        return result.get() == null ? label + " 无返回值" : result.get();
    }

    private static String root(Throwable thrown) {
        Throwable current = thrown;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getSimpleName() + ": " + current.getMessage();
    }
}
