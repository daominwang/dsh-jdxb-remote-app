package dev.dsh.jdxbremote;

import java.util.HashMap;
import java.util.Map;

/** Mirrors the plugin's access-secret length, character-count and entropy checks before any network request. */
final class SecretPolicy {
    private SecretPolicy() {}

    static void validate(char[] value) {
        if (value == null) throw new IllegalArgumentException("请输入访问秘密");
        int length = Character.codePointCount(value, 0, value.length);
        if (length == 0) throw new IllegalArgumentException("请输入访问秘密");
        if (length < 32) throw new IllegalArgumentException("访问秘密至少需要 32 个字符（本机随机生成值为 64 位）");
        Map<Integer, Integer> counts = new HashMap<>();
        for (int i = 0; i < value.length; ) {
            int cp = Character.codePointAt(value, i);
            if (cp <= 0x20 || cp == 0x7f) throw new IllegalArgumentException("访问秘密不能包含空格或控制字符");
            counts.merge(cp, 1, Integer::sum);
            i += Character.charCount(cp);
        }
        if (counts.size() < 8) throw new IllegalArgumentException("访问秘密看起来过于简单，请使用随机生成的访问秘密");
        double bits = 0.0;
        for (int count : counts.values()) {
            double p = (double) count / (double) length;
            bits -= count * (Math.log(p) / Math.log(2.0));
        }
        if (bits < 100.0) throw new IllegalArgumentException("访问秘密熵不足，请使用 32 字节以上随机生成的访问秘密");
    }
}
