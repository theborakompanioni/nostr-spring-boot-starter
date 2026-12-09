package org.tbk.nostr.relay;

import org.springframework.web.socket.WebSocketSession;
import org.tbk.nostr.relay.request.InvalidRequestException;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Assembles the text messages of a single websocket session from their fragments (partial messages).
 *
 * <p>Messages longer than {@code maxMessageLength} characters are not assembled (i.e. the memory needed is bounded):
 * they are refused with an {@link InvalidRequestException}, carrying the subscription id of {@code REQ} and
 * {@code COUNT} messages or the event id of {@code EVENT} messages, if it could be read (NIP-01: "OK messages MUST be
 * sent in response to EVENT messages", "CLOSED messages MUST be sent in response to a REQ when the relay refuses to
 * fulfill it"). Fragments of a message being refused are discarded, except for its beginning and a short tail, which
 * is scanned for the event id (clients serialize the {@code id} of an event in arbitrary order, e.g. after its
 * {@code content}).
 *
 * <p>Not thread-safe: websocket containers deliver the messages of a session one after another.
 */
final class MessageAssembler {

    private static final String ATTRIBUTE_NAME = MessageAssembler.class.getName();

    // the beginning of a message being refused, to read its type and subscription id (max length 64)
    private static final int HEAD_LENGTH = 256;

    // the end of the previous fragment, to find event ids spanning fragments
    private static final int TAIL_LENGTH = 128;

    private static final int RETAINED_CAPACITY = 64 * 1024;

    private static final Pattern EVENT_MESSAGE_PATTERN = Pattern.compile("^\\s*\\[\\s*\"EVENT\"\\s*,");

    private static final Pattern FILTER_MESSAGE_PATTERN = Pattern.compile("^\\s*\\[\\s*\"(REQ|COUNT)\"\\s*,\\s*\"([^\"\\\\]{1,64})\"");

    // the only unescaped `"id":` in a valid EVENT message is the id of the event (tags are arrays of strings, quotes in
    // strings are escaped)
    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f]{64})\"");

    private final int maxMessageLength;

    private final StringBuilder buffer = new StringBuilder();

    private long length;

    private boolean tooLarge;

    @Nullable
    private String head;

    @Nullable
    private String eventId;

    private String tail = "";

    MessageAssembler(int maxMessageLength) {
        if (maxMessageLength <= 0) {
            throw new IllegalArgumentException("'maxMessageLength' must be greater than zero");
        }
        this.maxMessageLength = maxMessageLength;
    }

    /**
     * Returns the assembler of the given session.
     */
    static MessageAssembler of(WebSocketSession session, int maxMessageLength) {
        Map<String, Object> attributes = session.getAttributes();
        synchronized (attributes) {
            return (MessageAssembler) attributes.computeIfAbsent(ATTRIBUTE_NAME, key -> new MessageAssembler(maxMessageLength));
        }
    }

    /**
     * @param fragment a fragment of a message
     * @param last     whether the fragment is the last one of the message
     * @return the complete message if {@code fragment} is its last fragment, {@code null} otherwise
     * @throws InvalidRequestException if {@code fragment} is the last fragment of a message that is too long
     */
    @Nullable
    String append(String fragment, boolean last) {
        if (last && length == 0 && fragment.length() <= maxMessageLength) {
            // the common case: a message that has not been fragmented
            return fragment;
        }

        length += fragment.length();
        if (!tooLarge && length > maxMessageLength) {
            tooLarge = true;
            String received = buffer.toString();
            buffer.setLength(0);
            buffer.trimToSize();
            String beginning = received.length() >= HEAD_LENGTH ? received : received + fragment;
            head = beginning.substring(0, Math.min(HEAD_LENGTH, beginning.length()));
            scan(received);
        }

        if (tooLarge) {
            scan(fragment);
        } else {
            buffer.append(fragment);
        }

        if (!last) {
            return null;
        }

        try {
            if (tooLarge) {
                throw tooLargeException();
            }
            return buffer.toString();
        } finally {
            reset();
        }
    }

    private void scan(String text) {
        if (eventId != null || text.isEmpty()) {
            return;
        }
        String scanned = tail + text;
        Matcher matcher = EVENT_ID_PATTERN.matcher(scanned);
        if (matcher.find()) {
            eventId = matcher.group(1);
        }
        tail = scanned.substring(Math.max(0, scanned.length() - TAIL_LENGTH));
    }

    private InvalidRequestException tooLargeException() {
        String message = "invalid: Message is too large. Maximum length is %d, got %d.".formatted(maxMessageLength, length);
        String beginning = head == null ? "" : head;

        if (EVENT_MESSAGE_PATTERN.matcher(beginning).find()) {
            return new InvalidRequestException(message, "EVENT", null, eventId, null);
        }
        Matcher matcher = FILTER_MESSAGE_PATTERN.matcher(beginning);
        if (matcher.find()) {
            return new InvalidRequestException(message, matcher.group(1), matcher.group(2));
        }
        return new InvalidRequestException(message, null, null);
    }

    private void reset() {
        buffer.setLength(0);
        if (buffer.capacity() > RETAINED_CAPACITY) {
            // do not keep the memory of a large message for the lifetime of the session
            buffer.trimToSize();
        }
        length = 0;
        tooLarge = false;
        head = null;
        eventId = null;
        tail = "";
    }
}
