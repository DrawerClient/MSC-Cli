package dev.msc.entity;

import dev.msc.protocol.play.PlayWire;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 本客户端见过的实体清单（id → {@link Entity}），以及「这个号我认得吗」这一件事。
 *
 * 服务端的实体号是**每个连接内**的整数，跨连接没意义，所以这张表是会话级的：
 * {@code remove_entities} 把条目摘掉，进服/换世界时整张 {@link #clear}。
 *
 * 收不到的号不新建条目：{@code move_entity_pos} 报来一个表里没有的 id，只计数（{@link #unknownMoves}）
 * 并照实说 —— 那通常意味着 add_entity 那一包在 MSC 只计数不解析的阶段被跳过了，
 * 拿一个凭空造的实体顶上位置，等于把「我知道有什么」变成「我猜有什么」。
 */
public final class ClientEntities {
    private static final int KEEP_REPORTED = 8;

    private final Map<Integer, Entity> byId = new LinkedHashMap<>();
    private int spawns;
    private int removals;
    private int moves;
    private int rotations;
    private int dataPackets;
    /** {@code set_entity_data} 的收尾情况：干净到 0xFF / 撞上没量过宽度的序列化器 / 帧先到头。 */
    private int cleanDataPackets;
    private int stalledDataPackets;
    private int truncatedDataPackets;
    private final Map<Integer, Integer> stalledSerializers = new TreeMap<>();
    private int unknownMoves;
    /** 摘掉的号里，有多少是表里本来就没有的（服务端自己也没发过 add_entity）。 */
    private int unknownRemovals;
    private final List<String> recent = new ArrayList<>();

    /** {@code add_entity} 那一包：建条目并收下头里的位姿。已存在的号按「重新发头」处理。 */
    public Entity spawn(PlayWire.AddEntity spawned) {
        Entity entity = byId.get(spawned.id());
        if (entity == null) {
            entity = new Entity(spawned);
            byId.put(spawned.id(), entity);
        } else {
            // 同号重发（服务端换维度/重生会这么做）：uuid 以最新一包为准，别拿旧的对不上
            entity.respawn(spawned);
        }
        spawns++;
        note("见 " + spawned.id() + " 类型 " + spawned.typeId());
        return entity;
    }

    /** {@code move_entity_*} 三包共用：短整数增量按 {@code VecDeltaCodec} 累加到新位置。 */
    public Entity applyMove(PlayWire.Move move) {
        Entity entity = byId.get(move.id());
        if (entity == null) {
            unknownMoves++;
            return null;
        }
        if (move.hasPosition()) {
            entity.applyDelta(move.deltaX(), move.deltaY(), move.deltaZ());
            moves++;
        }
        if (move.hasRotation()) {
            entity.applyRotation(move.yRot(), move.xRot());
            rotations++;
        }
        entity.setOnGround(move.onGround());
        entity.touched("move_entity");
        return entity;
    }

    /**
     * {@code set_entity_data}：只有索引 0（共享标志位）这一项是真解出来的，其余按原样记账。
     *
     * 停下的原因要分开数：**只报第一次**看不出问题 —— 四百包里可能头一包干净收尾、后面全靠撞unknown
     * 序列化器停下，所以这里逐包累计，交给 {@link #summary()} 原话说出来。
     */
    public void applyData(PlayWire.EntityData data) {
        dataPackets++;
        if (data.stoppedAtSerializer() == PlayWire.STOPPED_CLEAN) {
            cleanDataPackets++;
        } else if (data.stoppedAtSerializer() == PlayWire.STOPPED_TRUNCATED) {
            truncatedDataPackets++;
        } else {
            stalledDataPackets++;
            stalledSerializers.merge(data.stoppedAtSerializer(), 1, Integer::sum);
        }
        Entity entity = byId.get(data.id());
        if (entity != null) {
            entity.touched("set_entity_data");
            for (PlayWire.EntityDataEntry entry : data.entries()) {
                if (entry.index() == 0 && entry.value() instanceof Number flags) {
                    entity.setFlags(flags.intValue());
                }
            }
        }
    }

    public void applyHeadYaw(int id, byte yHeadRot) {
        Entity entity = byId.get(id);
        if (entity != null) {
            entity.applyHeadYaw(yHeadRot);
        }
    }

    public void applyMotion(int id, double[] velocity) {
        Entity entity = byId.get(id);
        if (entity != null && velocity != null && velocity.length == 3) {
            entity.setVelocity(velocity[0], velocity[1], velocity[2]);
        }
    }

    /** {@code remove_entities}：返回真被摘掉的号；表里没有的号计入 {@link #unknownRemovals}。 */
    public List<Integer> remove(Collection<Integer> ids) {
        List<Integer> removed = new ArrayList<>();
        for (int id : ids) {
            if (byId.remove(id) != null) {
                removed.add(id);
            } else {
                unknownRemovals++;
            }
        }
        removals += removed.size();
        if (!removed.isEmpty()) {
            note("别 " + removed);
        }
        return removed;
    }

    public Entity get(int id) {
        return byId.get(id);
    }

    public Collection<Entity> all() {
        return List.copyOf(byId.values());
    }

    public int size() {
        return byId.size();
    }

    public void clear() {
        byId.clear();
        recent.clear();
    }

    public int spawns() {
        return spawns;
    }

    public int removals() {
        return removals;
    }

    public int moves() {
        return moves;
    }

    public int rotations() {
        return rotations;
    }

    public int dataPackets() {
        return dataPackets;
    }

    public int unknownMoves() {
        return unknownMoves;
    }

    public int unknownRemovals() {
        return unknownRemovals;
    }

    /** 最活跃的几个（按这一轮被动过的次数倒序），用来判断「表里的位置是真跟出来的还是只见过一次」。 */
    public List<Entity> busiest(int limit) {
        List<Entity> sorted = new ArrayList<>(byId.values());
        sorted.sort((a, b) -> Integer.compare(b.updates(), a.updates()));
        return sorted.subList(0, Math.min(limit, sorted.size()));
    }

    /** 一行读数，探针与界面共用。 */
    public String summary() {
        return "实体 在场 " + byId.size() + " - 见 " + spawns + " / 别 " + removals
                + " - 位移包 " + moves + " - 转头 " + rotations
                + " - 数据 " + dataPackets + "（到 0xFF 收尾 " + cleanDataPackets
                + (stalledDataPackets == 0 ? "" : " - 停在没量过宽度的序列化器 " + stalledDataPackets)
                + (truncatedDataPackets == 0 ? "" : " - 帧先到头 " + truncatedDataPackets) + "）"
                + (unknownMoves == 0 ? "" : " - 对不上号的位移 " + unknownMoves)
                + (unknownRemovals == 0 ? "" : " - 没见过的号被摘 " + unknownRemovals)
                + stallDetail();
    }

    /** 撞停的号逐个列出来（按号升序）：光知道「有 40 包没解完」没法定位是哪一档序列化器拦的。 */
    private String stallDetail() {
        if (stalledSerializers.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder(" - 停在");
        stalledSerializers.forEach((id, count) -> text.append(' ').append(id).append('×').append(count));
        return text.toString();
    }

    public int cleanDataPackets() {
        return cleanDataPackets;
    }

    public int stalledDataPackets() {
        return stalledDataPackets;
    }

    public int truncatedDataPackets() {
        return truncatedDataPackets;
    }

    /** 撞停的序列化器号 → 次数（号是线上那枚 varint，名字问 {@link dev.msc.protocol.play.EntityDataSerializers}）。 */
    public Map<Integer, Integer> stalledSerializers() {
        return Map.copyOf(stalledSerializers);
    }

    /** 最近几件事，够探针按原话打出来，不至于两万行。 */
    public List<String> recent() {
        return List.copyOf(recent);
    }

    private void note(String what) {
        recent.add(what);
        if (recent.size() > KEEP_REPORTED * 4) {
            recent.subList(0, recent.size() - KEEP_REPORTED).clear();
        }
    }
}
