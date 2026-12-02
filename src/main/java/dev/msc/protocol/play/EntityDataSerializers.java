package dev.msc.protocol.play;

import dev.msc.protocol.packet.PacketBuffer;

/**
 * {@code set_entity_data} 每一项前面那枚 varint（序列化器号）在 1.21.11 上对应什么、值有几字节。
 *
 * 号的来源是 jar 的 {@code EntityDataSerializers.<clinit>}：那 39 次 {@code registerSerializer(BYTE / INT / …)}
 * 的**先后顺序**就是号（注册表是 {@code CrudeIncrementalIntIdentityHashBiMap}，从 0 起号）。
 * 顺序照 {@code javap -p -c} 数出来，和 wiki 上的旧表不一样 —— 1.21.11 把 BOOLEAN 提到 ROTATIONS 前面、
 * BLOCK_STATE 挪到 OPTIONAL_LIVING_ENTITY_REFERENCE 后面，所以这里不抄记忆，只抄数到的结果。
 *
 * 值的宽度同理，只有**量过**的才进这张表：
 * <ul>
 *   <li>{@code Rotations.STREAM_CODEC} 是 3 个 float（{@code c2800000 42800000 42000000} = -64/64/32 度），
 *       不是旧版的三枚字节 —— 见 {@code build-out/online-accept/wire4.log}；</li>
 *   <li>{@code ByteBufCodecs.VECTOR3F}/{@code QUATERNIONF} 是 3×/4× big-endian float；</li>
 *   <li>{@code Direction}/{@code Pose}/{@code HumanoidArm} 的 STREAM_CODEC 吃 varint（喂 {@code 8001} 时
 *       读掉两字节才发现的，不是按「枚举应该是一字节」猜的）；</li>
 *   <li>{@code EntityReference} 是**整整 16 字节的 UUID**（喂 8 字节报 {@code length(8) exceeds}），
 *       外面那层 {@code ByteBufCodecs.optional} 再加一枚 bool；</li>
 *   <li>{@code OPTIONAL_UNSIGNED_INT_CODEC}（{@code EntityDataSerializers$4}）是 varint，0=空，n&gt;0=n-1；
 *       {@code OPTIONAL_BLOCK_STATE_CODEC}（{@code $3}）也是 varint，但 0=空、非 0 **原样**当状态号；</li>
 *   <li>{@code optional(X)} = 一个 bool +（有值时）X。</li>
 * </ul>
 *
 * **没量过的一律不在表里**：COMPONENT / ITEM_STACK / PARTICLE(S) / VILLAGER_DATA / OPTIONAL_GLOBAL_POS /
 * 各种 VARIANT / RESOLVABLE_PROFILE / 四个生物状态枚举，宽度各自要连着注册表才能算。
 * 撞上这些就停下（{@link PlayWire#readSetEntityData} 把剩余字节数照实报出来），
 * 而不是拿一个猜的宽度把后面的项全读歪。
 */
public enum EntityDataSerializers {
    /** {@code ByteBufCodecs.BYTE}：一项标志位。 */
    BYTE(0) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readUnsignedByte();
        }
    },
    INT(1) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarInt();
        }
    },
    LONG(2) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarLong();
        }
    },
    FLOAT(3) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readFloat();
        }
    },
    STRING(4) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readString();
        }
    },
    BOOLEAN(8) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readBoolean();
        }
    },
    ROTATIONS(9) {
        @Override
        public Object read(PacketBuffer body) {
            return new float[]{body.readFloat(), body.readFloat(), body.readFloat()};
        }
    },
    BLOCK_POS(10) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readBlockPositionAsRecord();
        }
    },
    OPTIONAL_BLOCK_POS(11) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readBoolean() ? body.readBlockPositionAsRecord() : null;
        }
    },
    DIRECTION(12) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarInt();
        }
    },
    /** 指向另一个实体：{@code ByteBufCodecs.optional(EntityReference.STREAM_CODEC)}，即 bool + 16 字节 UUID。 */
    OPTIONAL_LIVING_ENTITY_REFERENCE(13) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readBoolean() ? body.readUuid() : null;
        }
    },
    /** 方块状态号（{@code idMapper(BLOCK_STATE_REGISTRY)}）—— 名字要问 {@code BlockStates}。 */
    BLOCK_STATE(14) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarInt();
        }
    },
    /**
     * {@code EntityDataSerializers$3}：一个 varint，0 = 空，非 0 直接当状态号（不是 n-1 那种偏移）。
     */
    OPTIONAL_BLOCK_STATE(15) {
        @Override
        public Object read(PacketBuffer body) {
            int raw = body.readVarInt();
            return raw == 0 ? null : raw;
        }
    },
    OPTIONAL_UNSIGNED_INT(19) {
        @Override
        public Object read(PacketBuffer body) {
            int raw = body.readVarInt();
            return raw == 0 ? null : raw - 1;
        }
    },
    /** 姿态：枚举序号（量过 {@code Pose.STREAM_CODEC}，STANDING=0x00、INHALING=0x11）。 */
    POSE(20) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarInt();
        }
    },
    VECTOR3(35) {
        @Override
        public Object read(PacketBuffer body) {
            return new float[]{body.readFloat(), body.readFloat(), body.readFloat()};
        }
    },
    QUATERNION(36) {
        @Override
        public Object read(PacketBuffer body) {
            return new float[]{body.readFloat(), body.readFloat(), body.readFloat(), body.readFloat()};
        }
    },
    HUMANOID_ARM(38) {
        @Override
        public Object read(PacketBuffer body) {
            return body.readVarInt();
        }
    };

    /** 这一项解不出来的时候界面用的词。 */
    public static final int TERMINATOR = 255;

    private final int id;

    EntityDataSerializers(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }

    /** 把值从缓冲里取走；调用方负责在这之前读过索引与号。 */
    public abstract Object read(PacketBuffer body);

    /** 号 → 序列化器；没登记（或 MSC 还没量过宽度）就回 null。 */
    public static EntityDataSerializers of(int id) {
        for (EntityDataSerializers serializer : values()) {
            if (serializer.id == id) {
                return serializer;
            }
        }
        return null;
    }

    /** 号有没有登记（界面用来区分「解不了」和「这版服务端没有这个号」）。 */
    public static boolean known(int id) {
        return of(id) != null;
    }

    /** 一行说明：认得出报名字，认不出报数字，不猜。 */
    public static String describe(int id) {
        EntityDataSerializers serializer = of(id);
        return serializer == null ? "序列化器 #" + id + "（宽度未量，停在这里）" : serializer.name().toLowerCase();
    }
}
