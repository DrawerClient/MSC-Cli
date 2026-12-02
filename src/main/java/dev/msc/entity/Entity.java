package dev.msc.entity;

import dev.msc.protocol.packet.PacketBuffer;

import java.util.UUID;

/**
 * MSC 这边的「一个实体」：{@code add_entity} 给的头、之后每个 {@code move_entity_*} 累加出来的位姿。
 *
 * 它是**可变的**，因为线上就是增量的：服务端只发相对上一次位移的 4096 分之一格的短整数
 * （{@code VecDeltaCodec}，jar 里 {@code TRUNCATION_STEPS = 4096.0}），客户端必须自己攒绝对坐标。
 * 攒错一次，之后每一包都错在新的基准上，越跟越偏 —— 所以位移规则只有这一处实现。
 *
 * 两条最容易写错的规则，都在 {@link #applyDelta}：
 * <ol>
 *   <li>某一轴的短整数是 <b>0</b> 时，那一轴**保持原值不动**（{@code VecDeltaCodec.decode} 直接取
 *       {@code base.x}），不是「加 0」。看着一样，其实不一样：加 0 会把坐标量化到 1/4096，
 *       一连几十包就把玩家吸到格网上；</li>
 *   <li>非零那几轴是「先把基准乘 4096 取整，再加增量，再除回来」，所以基准本身也被量化了一次。</li>
 * </ol>
 *
 * 角度是三枚字节，{@code Mth.unpackDegrees} = 字节 × 360 / 256（{@code javap net.minecraft.util.Mth} 现量）：
 * 服务端传的是**方位**而不是差值，所以这里直接覆盖，不累加。
 */
public final class Entity {
    /** {@code VecDeltaCodec.TRUNCATION_STEPS}：一格切成 4096 份。 */
    public static final double DELTA_SCALE = 4096.0;

    /** {@code Entity.FLAG_ONFIRE} 等七枚位（javap 该类的常量）。 */
    public static final int FLAG_ON_FIRE = 0;
    public static final int FLAG_SHIFT_KEY_DOWN = 1;
    public static final int FLAG_SPRINTING = 3;
    public static final int FLAG_SWIMMING = 4;
    public static final int FLAG_INVISIBLE = 5;
    public static final int FLAG_GLOWING = 6;
    public static final int FLAG_FALL_FLYING = 7;

    private final int id;
    private UUID uuid;
    private int typeId;

    private double x;
    private double y;
    private double z;
    private double velocityX;
    private double velocityY;
    private double velocityZ;
    private float yRot;
    private float xRot;
    private float headYaw;
    private boolean onGround;
    private int flags;
    /** 最后一次动到它的包名，用来判断「这个实体真在动」还是「只见过一次头」。 */
    private String lastUpdate;
    private int updates;

    Entity(dev.msc.protocol.play.PlayWire.AddEntity spawned) {
        id = spawned.id();
        respawn(spawned);
    }

    /**
     * {@code add_entity} 那一包：位置是绝对的，{@code movement} 是低精度速度，三枚字节是绝对角度。
     * 同号重发（换维度、重生）走同一条路，所以 uuid 与类型都跟着最新一包走。
     */
    void respawn(dev.msc.protocol.play.PlayWire.AddEntity spawned) {
        uuid = spawned.uuid();
        typeId = spawned.typeId();
        x = spawned.x();
        y = spawned.y();
        z = spawned.z();
        double[] movement = spawned.movement();
        if (movement != null && movement.length == 3) {
            velocityX = movement[0];
            velocityY = movement[1];
            velocityZ = movement[2];
        }
        xRot = unpackDegrees(spawned.xRot());
        yRot = unpackDegrees(spawned.yRot());
        headYaw = unpackDegrees(spawned.yHeadRot());
        // 1.21.11 的 add_entity 不带着地位（javap 该类的 encoder，末尾就是 data 那枚 varint），
        // 所以这里不猜：着地与否等第一个 move_entity_* 带来
        touched("add_entity");
    }

    public int id() {
        return id;
    }

    public UUID uuid() {
        return uuid;
    }

    /** 线上那枚注册表下标；名字要问 {@link EntityTypeNames}。 */
    public int typeId() {
        return typeId;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public float yRot() {
        return yRot;
    }

    public float xRot() {
        return xRot;
    }

    public float headYaw() {
        return headYaw;
    }

    public boolean onGround() {
        return onGround;
    }

    public int flags() {
        return flags;
    }

    public double velocityX() {
        return velocityX;
    }

    public double velocityY() {
        return velocityY;
    }

    public double velocityZ() {
        return velocityZ;
    }

    public String lastUpdate() {
        return lastUpdate;
    }

    public int updates() {
        return updates;
    }

    void touched(String by) {
        lastUpdate = by;
        updates++;
    }

    /**
     * {@code move_entity_pos} / {@code move_entity_pos_rot} 的三枚短整数。
     *
     * @return 有没有轴真动了（三轴全 0 时服务端表达的是「位置没变」，原值一个比特都不动）
     */
    public boolean applyDelta(short deltaX, short deltaY, short deltaZ) {
        if (deltaX == 0 && deltaY == 0 && deltaZ == 0) {
            touched("move_entity");
            return false;
        }
        x = deltaX == 0 ? x : (Math.round(x * DELTA_SCALE) + deltaX) / DELTA_SCALE;
        y = deltaY == 0 ? y : (Math.round(y * DELTA_SCALE) + deltaY) / DELTA_SCALE;
        z = deltaZ == 0 ? z : (Math.round(z * DELTA_SCALE) + deltaZ) / DELTA_SCALE;
        touched("move_entity");
        return true;
    }

    /** {@code move_entity_rot} / {@code move_entity_pos_rot}：字节是绝对方位，覆盖不是累加。 */
    public void applyRotation(byte yRot, byte xRot) {
        this.yRot = unpackDegrees(yRot);
        this.xRot = unpackDegrees(xRot);
        touched("move_entity_rot");
    }

    /** {@code rotate_head} 只动头。 */
    public void applyHeadYaw(byte yHeadRot) {
        this.headYaw = unpackDegrees(yHeadRot);
        touched("rotate_head");
    }

    /**
     * {@code entity_position_sync}：位置、速度、身体角度整份**覆盖**，这是服务端给的基准，不是增量。
     * 头向不在这包里（{@code PositionMoveRotation} 只有 yRot/xRot），所以 headYaw 留着不动，
     * 等下一个 {@code rotate_head} 带来 —— 拿身体角度冒充头向是猜。
     */
    public void teleport(dev.msc.protocol.play.PlayWire.PositionSync sync) {
        if (sync.position() != null && sync.position().length == 3) {
            x = sync.position()[0];
            y = sync.position()[1];
            z = sync.position()[2];
        }
        if (sync.movement() != null && sync.movement().length == 3) {
            velocityX = sync.movement()[0];
            velocityY = sync.movement()[1];
            velocityZ = sync.movement()[2];
        }
        yRot = sync.yRot();
        xRot = sync.xRot();
        onGround = sync.onGround();
        touched("entity_position_sync");
    }

    public void setOnGround(boolean onGround) {
        this.onGround = onGround;
    }

    /**
     * {@code set_entity_motion}：1.21.11 这包的速度是 {@code LpVec3}（{@code javap} 该类，
     * {@code readVarInt(id)} 之后紧跟 {@code readLpVec3}），解出来是**已还原的 double 三轴**，
     * 不是 4096 分之一的短整数，所以这里直接覆盖。
     */
    public void setVelocity(double x, double y, double z) {
        velocityX = x;
        velocityY = y;
        velocityZ = z;
        touched("set_entity_motion");
    }

    /** {@code set_entity_data} 索引 0 那枚字节（{@code Entity.DATA_SHARED_FLAGS_ID}）。 */
    public void setFlags(int flags) {
        this.flags = flags & 0xFF;
        touched("set_entity_data");
    }

    public boolean onFire() {
        return bit(FLAG_ON_FIRE);
    }

    public boolean crouching() {
        return bit(FLAG_SHIFT_KEY_DOWN);
    }

    public boolean sprinting() {
        return bit(FLAG_SPRINTING);
    }

    public boolean swimming() {
        return bit(FLAG_SWIMMING);
    }

    public boolean invisible() {
        return bit(FLAG_INVISIBLE);
    }

    public boolean glowing() {
        return bit(FLAG_GLOWING);
    }

    public boolean fallFlying() {
        return bit(FLAG_FALL_FLYING);
    }

    private boolean bit(int index) {
        return (flags & (1 << index)) != 0;
    }

    /** 界面与日志共用的一行。类型名由调用方拿 {@link EntityTypeNames} 拼，这里不猜。 */
    public String positionLine() {
        return String.format("实体 %d (%.3f, %.3f, %.3f) 视角=%.1f/%.1f 头=%.1f 速度=(%.3f, %.3f, %.3f)%s",
                id, x, y, z, yRot, xRot, headYaw, velocityX, velocityY, velocityZ,
                onGround ? " 着地" : " 空中");
    }

    /** 一行列出当前置起的标志位，全空就说全空。 */
    public String flagLine() {
        StringBuilder text = new StringBuilder();
        append(text, "着火", onFire());
        append(text, "潜行", crouching());
        append(text, "疾跑", sprinting());
        append(text, "游泳", swimming());
        append(text, "隐形", invisible());
        append(text, "发光", glowing());
        append(text, "鞘翅", fallFlying());
        return text.isEmpty() ? "无标志位" : text.toString();
    }

    private static void append(StringBuilder text, String label, boolean set) {
        if (!set) {
            return;
        }
        if (!text.isEmpty()) {
            text.append(' ');
        }
        text.append(label);
    }

    /** {@code Mth.unpackDegrees}：字节 × 360 ÷ 256，字节是有符号的。 */
    public static float unpackDegrees(byte packed) {
        return packed * 360.0F / 256.0F;
    }

    /** 服务端写侧的反向：{@code Mth.packDegrees} = floor(角度 × 256 / 360)。 */
    public static byte packDegrees(float degrees) {
        return (byte) Math.floor(degrees * 256.0F / 360.0F);
    }

    /** 一个方块坐标的引用值：{@code set_entity_data} 的 BLOCK_POS 那类字段拆出来用得上。 */
    public PacketBuffer.BlockPosition blockPosition() {
        return new PacketBuffer.BlockPosition((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    }
}
