package org.tbk.nostr.store.codec;

/**
 * Kind ranges of NIP-01.
 */
public final class Kinds {
    public static final int DELETION = 5;
    public static final int VANISH = 62;
    public static final int GIFT_WRAP = 1059;
    public static final int MAX = 65_535;

    private Kinds() {
        throw new UnsupportedOperationException();
    }

    public static boolean isReplaceable(int kind) {
        return kind == 0 || kind == 3 || (kind >= 10_000 && kind < 20_000);
    }

    public static boolean isEphemeral(int kind) {
        return kind >= 20_000 && kind < 30_000;
    }

    public static boolean isAddressable(int kind) {
        return kind >= 30_000 && kind < 40_000;
    }

    /**
     * Replaceable or addressable: at most one version per address is stored.
     */
    public static boolean hasAddress(int kind) {
        return isReplaceable(kind) || isAddressable(kind);
    }
}
