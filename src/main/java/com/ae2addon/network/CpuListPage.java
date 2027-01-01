package com.ae2addon.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/** 两种 CPU 列表共用的有序分包头。即使每行都是三字节字符，一包也小于 1 MiB。 */
public record CpuListPage(int containerId, int syncId, int offset, int total) {
    static final int MAX_CHARS = 4096;
    private static final int PAGE_SIZE = 64;

    public CpuListPage {
        if (total < 0 || offset < 0 || offset % PAGE_SIZE != 0 || offset >= Math.max(1, total)) {
            throw new IllegalArgumentException("Invalid CPU list offset " + offset + "/" + total);
        }
    }

    int size() {
        return Math.min(PAGE_SIZE, total - offset);
    }

    static CpuListPage read(FriendlyByteBuf buf) {
        return new CpuListPage(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    void write(FriendlyByteBuf buf, int rows) {
        if (rows != size()) throw new IllegalArgumentException("Invalid CPU page length");
        buf.writeVarInt(containerId);
        buf.writeVarInt(syncId);
        buf.writeVarInt(offset);
        buf.writeVarInt(total);
    }

    public static <T> void send(int menu, int revision, List<T> rows, BiConsumer<CpuListPage, List<T>> send) {
        int offset = 0;
        do {
            var page = new CpuListPage(menu, revision, offset, rows.size());
            int end = offset + page.size();
            send.accept(page, List.copyOf(rows.subList(offset, end)));
            offset = end;
        } while (offset < rows.size());
    }

    /** 每个菜单的每种列表独立缓存。只在同一版的所有连续行都收到后替换当前视图。 */
    public static final class Receiver<T> {
        private int revision;
        private int total;
        private List<T> pending;

        public void accept(int menu, CpuListPage page, List<T> rows, java.util.function.Consumer<List<T>> publish) {
            if (page.containerId != menu || rows.size() != page.size()) return;
            if (page.offset == 0 && page.syncId > revision) {
                revision = page.syncId;
                total = page.total;
                pending = new ArrayList<>();
            }
            if (pending == null || page.syncId != revision || page.total != total || page.offset != pending.size()) return;
            pending.addAll(rows);
            if (pending.size() == total) {
                var result = pending;
                pending = null;
                publish.accept(result);
            }
        }
    }
}
