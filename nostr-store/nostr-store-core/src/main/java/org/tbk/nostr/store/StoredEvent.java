package org.tbk.nostr.store;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.store.codec.Hex;

/**
 * An event as it is stored: {@code tagsJson} and {@code contentJson} are canonical JSON fragments.
 *
 * @param seq       the internal key (arrival order)
 * @param expiresAt {@code null} if the event does not expire
 */
public record StoredEvent(long seq,
                          byte[] id,
                          byte[] pubkey,
                          long createdAt,
                          int kind,
                          String tagsJson,
                          String contentJson,
                          byte[] sig,
                          Long expiresAt) {

    /**
     * The event as JSON, assembled without parsing or escaping.
     */
    public String toJson() {
        StringBuilder sb = new StringBuilder(256 + tagsJson.length() + contentJson.length());
        sb.append("{\"id\":\"");
        Hex.append(sb, id);
        sb.append("\",\"pubkey\":\"");
        Hex.append(sb, pubkey);
        sb.append("\",\"created_at\":").append(createdAt)
                .append(",\"kind\":").append(kind)
                .append(",\"tags\":").append(tagsJson)
                .append(",\"content\":").append(contentJson)
                .append(",\"sig\":\"");
        Hex.append(sb, sig);
        return sb.append("\"}").toString();
    }

    public Event toEvent() {
        return JsonReader.fromJson(toJson(), Event.newBuilder());
    }

    public boolean isExpired(long now) {
        return expiresAt != null && expiresAt <= now;
    }
}
