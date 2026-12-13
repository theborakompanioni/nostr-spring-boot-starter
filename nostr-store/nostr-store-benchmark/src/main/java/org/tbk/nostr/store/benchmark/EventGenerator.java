package org.tbk.nostr.store.benchmark;

import fr.acinq.secp256k1.Secp256k1;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.stream.IntStream;

/**
 * Generates a deterministic synthetic data set of signed events, one JSON object per line, in publication order.
 *
 * <p>Events are composed sequentially from one seeded random sequence and signed in parallel in batches that are
 * written in order, so the output depends on the seed and the number of events only.
 */
final class EventGenerator {

    /** The latest {@code created_at} of regular events. */
    static final long TIME_END = 1_765_000_000L;

    /** Events are spread over two years. */
    static final long TIME_SPAN = 2 * 365 * 86_400L;

    /** One author per 20 events, at least 1,000. */
    static final int EVENTS_PER_AUTHOR = 20;

    static final int MIN_AUTHORS = 1_000;

    /** Author activity: the probability of rank r is proportional to 1 / r^0.8. */
    static final double AUTHOR_EXPONENT = 0.8;

    static final int HASHTAGS = 2_000;

    /** Hashtag popularity: the probability of rank r is proportional to 1 / r. */
    static final double HASHTAG_EXPONENT = 1.0;

    /** Share of {@code e} references that go to the fixed set of hot notes (chosen with probability 1 / r). */
    static final double HOT_REFERENCE_SHARE = 0.10;

    static final double HOT_EXPONENT = 1.0;

    /** Other references go to one of the most recent notes: {@code age = window * u^3}. */
    static final int RECENT_NOTES = 1 << 20;

    /** The share of authors whose first event is a profile. */
    static final double FIRST_EVENT_PROFILE_SHARE = 0.5;

    // cumulative shares of kinds: notes 57.5%, reactions 25%, reposts 5%, profile updates 0.5% (plus first events),
    // follow lists 1%, long-form 1%, deletions 0.5%, replies 9.5%
    private static final double UP_TO_NOTE = 0.575;
    private static final double UP_TO_REACTION = 0.825;
    private static final double UP_TO_REPOST = 0.875;
    private static final double UP_TO_PROFILE = 0.880;
    private static final double UP_TO_FOLLOWS = 0.890;
    private static final double UP_TO_LONG_FORM = 0.900;
    private static final double UP_TO_DELETION = 0.905;

    private static final int KIND_PROFILE = 0;
    private static final int KIND_NOTE = 1;
    private static final int KIND_FOLLOWS = 3;
    private static final int KIND_DELETION = 5;
    private static final int KIND_REPOST = 6;
    private static final int KIND_REACTION = 7;
    private static final int KIND_LONG_FORM = 30_023;

    private static final int MAX_FOLLOWS = 2_000;
    private static final int OWN_NOTES = 3;
    private static final int TRACKED_RANKS = 64;
    private static final int BATCH_SIZE = 1_024;

    private static final byte[][] WORDS = words("the of and to in is that for it as was with be by on not he this are or his from at which but "
            + "have an had they you were their one all we can her has there been if more when will would who so no out up into "
            + "relay event note key sign zap nostr bitcoin block chain client server feed post reply like follow list profile "
            + "time day night year week today tomorrow people world life work home city music coffee book game code build ship "
            + "good great new old first last long little own other right big high small large next early young important few "
            + "public same able think know make see look come want give use find tell ask seem feel try leave call keep let "
            + "begin help talk turn start show hear play run move live believe hold bring happen write provide sit stand lose "
            + "pay meet include continue set learn change lead understand watch stop create speak read allow add spend grow open");

    private static final byte[][] REACTIONS = words("+ + + + + + + + + + + + + + + + + - :fire: :heart: :100: :shaka: lol");

    private final long count;
    private final long seed;
    private final int threads;
    private final SplitMix random;
    private final MessageDigest sha256 = newSha256();

    private final int authors;
    private final byte[] publicKeysHex;
    private final Zipf authorZipf;
    private final Zipf hashtagZipf;
    private final Zipf hotZipf;
    private final byte[][] hashtags;

    private final int[] eventsPerAuthor;
    private final int[] notesPerAuthor;
    private final int[] referencesPerAuthor;
    private final int[] ownNotes;
    private final int[] followStamp;
    private final int[] pickedHashtags = new int[4];
    private int followGeneration;

    private final int hotCapacity;
    private final byte[] hotIdsHex;
    private final int[] hotAuthors;
    private final int[] hotReactions;
    private int hotCount;

    private final int recentCapacity;
    private final byte[] recentIdsHex;
    private final int[] recentAuthors;
    private final int[] recentCreatedAt;
    private long noteSequence;

    private final int[] hashtagUses;
    private final int[] authorWithReference = new int[TRACKED_RANKS * TRACKED_RANKS];
    private final int[] referenceWithHashtag = new int[TRACKED_RANKS * HASHTAGS];
    private final Map<Integer, Long> eventsPerKind = new LinkedHashMap<>();

    private final ByteBuilder tags = new ByteBuilder(4_096);
    private final ByteBuilder content = new ByteBuilder(4_096);
    private final ByteBuilder text = new ByteBuilder(4_096);
    private final ByteBuilder canonical = new ByteBuilder(8_192);

    private byte[] referenceIds;
    private int referenceOffset;
    private int referenceAuthor;
    private int referenceHotSlot;

    private long minCreatedAt = Long.MAX_VALUE;
    private long maxCreatedAt;
    private int maxTags;
    private long maxEventBytes;
    private long totalBytes;

    private EventGenerator(long count, long seed, int threads) {
        if (count <= 0) {
            throw new IllegalArgumentException("'count' must be greater than zero");
        }
        this.count = count;
        this.seed = seed;
        this.threads = Math.max(1, threads);
        this.random = new SplitMix(seed);
        this.authors = (int) Math.max(MIN_AUTHORS, count / EVENTS_PER_AUTHOR);
        this.publicKeysHex = derivePublicKeys(seed, authors);
        this.authorZipf = new Zipf(authors, AUTHOR_EXPONENT);
        this.hashtagZipf = new Zipf(HASHTAGS, HASHTAG_EXPONENT);
        this.hashtags = new byte[HASHTAGS][];
        for (int i = 0; i < HASHTAGS; i++) {
            String word = new String(WORDS[i % WORDS.length], StandardCharsets.US_ASCII);
            hashtags[i] = (i < WORDS.length ? word : word + i / WORDS.length).getBytes(StandardCharsets.US_ASCII);
        }
        this.eventsPerAuthor = new int[authors];
        this.notesPerAuthor = new int[authors];
        this.referencesPerAuthor = new int[authors];
        this.ownNotes = new int[authors * OWN_NOTES];
        this.followStamp = new int[authors];
        this.hotCapacity = (int) Math.max(256, Math.min(65_536, count / 50));
        this.hotZipf = new Zipf(hotCapacity, HOT_EXPONENT);
        this.hotIdsHex = new byte[hotCapacity * 64];
        this.hotAuthors = new int[hotCapacity];
        this.hotReactions = new int[hotCapacity];
        this.recentCapacity = (int) Math.min(RECENT_NOTES, count);
        this.recentIdsHex = new byte[recentCapacity * 64];
        this.recentAuthors = new int[recentCapacity];
        this.recentCreatedAt = new int[recentCapacity];
        this.hashtagUses = new int[HASHTAGS];
    }

    /**
     * Writes {@code count} events to {@code out} and returns the manifest of the data set.
     *
     * @param progress called with the number of events written so far
     */
    static Map<String, Object> generate(long count, long seed, int threads, OutputStream out, LongConsumer progress) throws IOException {
        return new EventGenerator(count, seed, threads).run(out, progress);
    }

    /**
     * Returns the private key of an author: {@code sha256("nostr-store-benchmark:<seed>:<author>")}.
     */
    static byte[] privateKey(MessageDigest sha256, long seed, int author) {
        return sha256.digest("nostr-store-benchmark:%d:%d".formatted(seed, author).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derivePublicKeys(long seed, int authors) {
        byte[] hex = new byte[authors * 64];
        Secp256k1 secp256k1 = Secp256k1.get();
        IntStream.range(0, authors).parallel().forEach(author -> {
            byte[] publicKey = secp256k1.pubkeyCreate(privateKey(newSha256(), seed, author));
            // the x-only public key is the x coordinate of the uncompressed key (0x04 || x || y)
            byte[] encoded = new ByteBuilder(64).appendHex(publicKey, 1, 32).toByteArray();
            System.arraycopy(encoded, 0, hex, author * 64, 64);
        });
        return hex;
    }

    private Map<String, Object> run(OutputStream out, LongConsumer progress) throws IOException {
        ExecutorService signers = Executors.newFixedThreadPool(threads + 1);
        BlockingQueue<Future<Signed>> pending = new ArrayBlockingQueue<>(threads * 2);
        try {
            Future<Long> writer = signers.submit(() -> write(pending, out, progress));
            List<Draft> batch = new ArrayList<>(BATCH_SIZE);
            for (long i = 0; i < count; i++) {
                batch.add(next(i));
                if (batch.size() == BATCH_SIZE || i == count - 1) {
                    List<Draft> drafts = batch;
                    batch = new ArrayList<>(BATCH_SIZE);
                    enqueue(pending, signers.submit(() -> sign(drafts)), writer);
                }
            }
            enqueue(pending, signers.submit(() -> new Signed(new byte[0], 0)), writer);
            totalBytes = writer.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while generating events", e);
        } catch (ExecutionException e) {
            throw new IOException("Generating events failed", e.getCause());
        } finally {
            signers.shutdownNow();
        }
        return manifest();
    }

    private static void enqueue(BlockingQueue<Future<Signed>> pending, Future<Signed> signed, Future<Long> writer)
            throws InterruptedException, ExecutionException {
        while (!pending.offer(signed, 1, TimeUnit.SECONDS)) {
            if (writer.isDone()) {
                // the writer failed: this throws its exception
                writer.get();
                throw new IllegalStateException("Writer stopped unexpectedly");
            }
        }
    }

    private static long write(BlockingQueue<Future<Signed>> pending, OutputStream sink, LongConsumer progress)
            throws IOException, InterruptedException, ExecutionException {
        long bytes = 0;
        long events = 0;
        while (true) {
            Signed signed = pending.take().get();
            if (signed.events == 0) {
                return bytes;
            }
            sink.write(signed.lines);
            bytes += signed.lines.length;
            events += signed.events;
            progress.accept(events);
        }
    }

    private Signed sign(List<Draft> drafts) {
        Secp256k1 secp256k1 = Secp256k1.get();
        MessageDigest digest = newSha256();
        ByteBuilder lines = new ByteBuilder(drafts.size() * 512);
        for (Draft draft : drafts) {
            // no auxiliary randomness: signatures are deterministic
            byte[] signature = secp256k1.signSchnorr(draft.id, privateKey(digest, seed, draft.author), null);
            lines.append("{\"id\":\"").appendHex(draft.id, 0, 32)
                    .append("\",\"pubkey\":\"").append(publicKeysHex, draft.author * 64, 64)
                    .append("\",\"created_at\":").appendNumber(draft.createdAt)
                    .append(",\"kind\":").appendNumber(draft.kind)
                    .append(",\"tags\":").append(draft.tagsAndContent, 0, draft.tagsLength)
                    .append(",\"content\":").append(draft.tagsAndContent, draft.tagsLength + 1, draft.tagsAndContent.length - draft.tagsLength - 1)
                    .append(",\"sig\":\"").appendHex(signature, 0, 64)
                    .append("\"}\n");
        }
        return new Signed(lines.toByteArray(), drafts.size());
    }

    private Draft next(long index) {
        int author = authorZipf.sample(random);
        long createdAt = createdAt(index);
        int kind = KIND_NOTE;
        int tagCount = 0;
        tags.reset();
        content.reset();

        double roll = random.nextDouble();
        boolean firstEventProfile = eventsPerAuthor[author] == 0 && random.nextDouble() < FIRST_EVENT_PROFILE_SHARE;
        if (firstEventProfile || (roll >= UP_TO_REPOST && roll < UP_TO_PROFILE)) {
            kind = KIND_PROFILE;
            text.reset();
            text.append("{\"name\":\"").append(WORDS[random.nextInt(WORDS.length)]).appendNumber(author).append("\",\"about\":\"");
            appendText(text, 20 + random.nextInt(100));
            text.append("\",\"picture\":\"https://example.org/avatars/").appendNumber(random.nextInt(1_000_000)).append(".png\"}");
            content.appendJsonEscaped(text);
        } else if (roll < UP_TO_NOTE) {
            appendText(content, 50 + random.nextInt(251));
            if (random.nextDouble() < 0.2) {
                tagCount += appendHashtags(1 + random.nextInt(3), -1);
            }
        } else if (roll < UP_TO_REPOST) {
            if (pickReference()) {
                kind = roll < UP_TO_REACTION ? KIND_REACTION : KIND_REPOST;
                tagCount += appendReference(author);
                if (kind == KIND_REACTION) {
                    content.append(REACTIONS[random.nextInt(REACTIONS.length)]);
                    if (referenceHotSlot >= 0) {
                        hotReactions[referenceHotSlot]++;
                    }
                }
            } else {
                appendText(content, 50 + random.nextInt(251));
            }
        } else if (roll < UP_TO_FOLLOWS) {
            kind = KIND_FOLLOWS;
            tagCount += appendFollows();
        } else if (roll < UP_TO_LONG_FORM) {
            kind = KIND_LONG_FORM;
            tags.append("[\"d\",\"article-").appendNumber(random.nextInt(5)).append("\"],[\"title\",\"");
            appendText(tags, 20 + random.nextInt(40));
            tags.append("\"]");
            tagCount += 2 + appendHashtags(1 + random.nextInt(2), -1);
            appendText(content, 500 + random.nextInt(2_501));
        } else if (roll < UP_TO_DELETION) {
            int deleting = findAuthorWithOwnNotes(author);
            if (deleting >= 0) {
                kind = KIND_DELETION;
                author = deleting;
                int targets = 1 + random.nextInt(OWN_NOTES);
                long latest = 0;
                for (int i = 0; i < OWN_NOTES && tagCount < targets; i++) {
                    int slot = author * OWN_NOTES + i;
                    if (isOwnNote(author, ownNotes[slot])) {
                        int position = (int) ((ownNotes[slot] - 1L) % recentCapacity);
                        appendTagSeparator();
                        tags.append("[\"e\",\"").append(recentIdsHex, position * 64, 64).append("\"]");
                        latest = Math.max(latest, recentCreatedAt[position]);
                        ownNotes[slot] = 0;
                        tagCount++;
                    }
                }
                // a deletion is never older than the events it deletes
                createdAt = Math.max(createdAt, latest + 1);
            } else {
                appendText(content, 50 + random.nextInt(251));
            }
        } else {
            if (pickReference()) {
                tagCount += appendReference(author);
                if (random.nextDouble() < 0.5) {
                    tagCount += appendHashtags(1 + random.nextInt(2), referenceAuthor);
                }
            }
            appendText(content, 50 + random.nextInt(251));
        }

        canonical.reset();
        canonical.append("[0,\"").append(publicKeysHex, author * 64, 64).append("\",").appendNumber(createdAt)
                .append(',').appendNumber(kind).append(',');
        int segmentStart = canonical.length();
        canonical.append('[').append(tags).append(']');
        int tagsLength = canonical.length() - segmentStart;
        canonical.append(",\"").append(content).append("\"]");
        byte[] bytes = canonical.toByteArray();
        byte[] id = sha256.digest(bytes);
        byte[] tagsAndContent = new byte[bytes.length - segmentStart - 1];
        System.arraycopy(bytes, segmentStart, tagsAndContent, 0, tagsAndContent.length);

        if (kind == KIND_NOTE) {
            remember(author, createdAt, id);
            notesPerAuthor[author]++;
        } else if (kind == KIND_REPOST) {
            notesPerAuthor[author]++;
        }
        eventsPerAuthor[author]++;
        eventsPerKind.merge(kind, 1L, Long::sum);
        minCreatedAt = Math.min(minCreatedAt, createdAt);
        maxCreatedAt = Math.max(maxCreatedAt, createdAt);
        maxTags = Math.max(maxTags, tagCount);
        // id, public key, signature, keys and punctuation add about 340 bytes to the tags and content
        maxEventBytes = Math.max(maxEventBytes, tagsAndContent.length + 341L);
        return new Draft(author, createdAt, kind, id, tagsAndContent, tagsLength);
    }

    /**
     * Mostly increasing with the publication order; about one in eight events is backdated by up to 30 days.
     */
    private long createdAt(long index) {
        long base = TIME_END - TIME_SPAN + (long) (TIME_SPAN * ((index + 1) / (double) count));
        double roll = random.nextDouble();
        long backdated;
        if (roll < 0.10) {
            // exponentially distributed, one hour on average, at most seven days
            backdated = Math.min(7 * 86_400L, (long) (-StrictMath.log(1 - random.nextDouble()) * 3_600));
        } else if (roll < 0.12) {
            backdated = random.nextInt(30 * 86_400);
        } else {
            backdated = random.nextInt(60);
        }
        return base - backdated;
    }

    private void appendText(ByteBuilder target, int length) {
        int end = target.length() + length;
        while (target.length() < end) {
            target.append(WORDS[random.nextInt(WORDS.length)]).append(' ');
        }
        target.truncate(end);
        if (target.last() == ' ') {
            target.setLast((byte) '.');
        }
    }

    private void appendTagSeparator() {
        if (tags.length() > 0) {
            tags.append(',');
        }
    }

    private int appendHashtags(int number, int referencedAuthor) {
        int appended = 0;
        for (int i = 0; i < number; i++) {
            int hashtag = hashtagZipf.sample(random);
            boolean duplicate = false;
            for (int j = 0; j < appended; j++) {
                duplicate |= pickedHashtags[j] == hashtag;
            }
            if (duplicate) {
                continue;
            }
            pickedHashtags[appended] = hashtag;
            appendTagSeparator();
            tags.append("[\"t\",\"").append(hashtags[hashtag]).append("\"]");
            hashtagUses[hashtag]++;
            if (referencedAuthor >= 0 && referencedAuthor < TRACKED_RANKS) {
                referenceWithHashtag[referencedAuthor * HASHTAGS + hashtag]++;
            }
            appended++;
        }
        return appended;
    }

    /**
     * Picks an earlier note: a hot one, or one of the most recent ones (the more recent, the more likely).
     */
    private boolean pickReference() {
        if (noteSequence == 0) {
            return false;
        }
        if (hotCount > 0 && random.nextDouble() < HOT_REFERENCE_SHARE) {
            int slot = hotZipf.sample(random) % hotCount;
            referenceIds = hotIdsHex;
            referenceOffset = slot * 64;
            referenceAuthor = hotAuthors[slot];
            referenceHotSlot = slot;
            return true;
        }
        long window = Math.min(noteSequence, recentCapacity);
        double uniform = random.nextDouble();
        long age = (long) (window * uniform * uniform * uniform);
        long sequence = noteSequence - 1 - age;
        int position = (int) (sequence % recentCapacity);
        referenceIds = recentIdsHex;
        referenceOffset = position * 64;
        referenceAuthor = recentAuthors[position];
        // the first notes are the hot ones
        referenceHotSlot = sequence < hotCount ? (int) sequence : -1;
        return true;
    }

    private int appendReference(int author) {
        appendTagSeparator();
        tags.append("[\"e\",\"").append(referenceIds, referenceOffset, 64).append("\"],[\"p\",\"")
                .append(publicKeysHex, referenceAuthor * 64, 64).append("\"]");
        referencesPerAuthor[referenceAuthor]++;
        if (author < TRACKED_RANKS && referenceAuthor < TRACKED_RANKS && author != referenceAuthor) {
            authorWithReference[author * TRACKED_RANKS + referenceAuthor]++;
        }
        return 2;
    }

    /**
     * Follow list sizes are heavy-tailed: {@code 50 / u^0.75}, at most 2,000 and at most half of all authors.
     */
    private int appendFollows() {
        int size = (int) Math.min(Math.min(MAX_FOLLOWS, authors / 2), 50 * StrictMath.pow(1 - random.nextDouble(), -0.75));
        followGeneration++;
        int appended = 0;
        for (int attempts = 0; appended < size && attempts < size * 4; attempts++) {
            // half of the follows are popular authors, the other half are uniformly chosen
            int followed = (attempts & 1) == 0 ? authorZipf.sample(random) : random.nextInt(authors);
            if (followStamp[followed] != followGeneration) {
                followStamp[followed] = followGeneration;
                appendTagSeparator();
                tags.append("[\"p\",\"").append(publicKeysHex, followed * 64, 64).append("\"]");
                referencesPerAuthor[followed]++;
                appended++;
            }
        }
        return appended;
    }

    private int findAuthorWithOwnNotes(int firstCandidate) {
        int candidate = firstCandidate;
        for (int attempts = 0; attempts < 8; attempts++) {
            for (int i = 0; i < OWN_NOTES; i++) {
                if (isOwnNote(candidate, ownNotes[candidate * OWN_NOTES + i])) {
                    return candidate;
                }
            }
            candidate = authorZipf.sample(random);
        }
        return -1;
    }

    private boolean isOwnNote(int author, int sequencePlusOne) {
        if (sequencePlusOne == 0 || noteSequence - (sequencePlusOne - 1L) > recentCapacity) {
            return false;
        }
        return recentAuthors[(int) ((sequencePlusOne - 1L) % recentCapacity)] == author;
    }

    private void remember(int author, long createdAt, byte[] id) {
        byte[] hex = new ByteBuilder(64).appendHex(id, 0, 32).toByteArray();
        int position = (int) (noteSequence % recentCapacity);
        System.arraycopy(hex, 0, recentIdsHex, position * 64, 64);
        recentAuthors[position] = author;
        recentCreatedAt[position] = (int) createdAt;
        if (hotCount < hotCapacity) {
            // the first notes are the hot ones: they are never deleted
            System.arraycopy(hex, 0, hotIdsHex, hotCount * 64, 64);
            hotAuthors[hotCount] = author;
            hotCount++;
        } else if (noteSequence < Integer.MAX_VALUE - 1) {
            ownNotes[author * OWN_NOTES + notesPerAuthor[author] % OWN_NOTES] = (int) (noteSequence + 1);
        }
        noteSequence++;
    }

    private Map<String, Object> manifest() {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("seed", seed);
        manifest.put("events", count);
        manifest.put("bytes", totalBytes);
        manifest.put("authors", authors);
        manifest.put("timeStart", minCreatedAt);
        manifest.put("timeEnd", maxCreatedAt);
        manifest.put("maxTagsPerEvent", maxTags);
        manifest.put("maxEventBytesApprox", maxEventBytes);
        Map<String, Object> kinds = new LinkedHashMap<>();
        eventsPerKind.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(it -> kinds.put(String.valueOf(it.getKey()), it.getValue()));
        manifest.put("eventsPerKind", kinds);
        manifest.put("distributions", distributions());

        List<Integer> hottest = top(referencesPerAuthor, authors, 50);
        manifest.put("hottestP", publicKey(hottest.get(0)));
        manifest.put("hottestPCount", referencesPerAuthor[hottest.get(0)]);
        manifest.put("hotP", hottest.stream().map(this::publicKey).toList());

        List<Integer> viral = top(hotReactions, hotCount, 20);
        manifest.put("viralE", viral.isEmpty() ? null : hotId(viral.get(0)));
        manifest.put("viralECount", viral.isEmpty() ? 0 : hotReactions[viral.get(0)]);
        manifest.put("viralEvents", viral.stream().map(this::hotId).toList());

        int mostActive = top(eventsPerAuthor, authors, 1).get(0);
        manifest.put("mostActiveAuthor", publicKey(mostActive));
        manifest.put("mostActiveAuthorCount", eventsPerAuthor[mostActive]);

        // authors are ranked by expected activity: the lower half is "low-activity", large feeds use the upper half
        manifest.put("lowActivityAuthors", spread(authors / 2, authors, 2_000));
        manifest.put("feedAuthors", spread(0, authors / 2, 2_000));

        int hashtag = top(hashtagUses, HASHTAGS, 1).get(0);
        manifest.put("hotHashtag", ascii(hashtags[hashtag]));
        manifest.put("hotHashtagCount", hashtagUses[hashtag]);

        int tagPair = top(referenceWithHashtag, referenceWithHashtag.length, 1).get(0);
        Map<String, Object> coOccurringTags = new LinkedHashMap<>();
        coOccurringTags.put("p", publicKey(tagPair / HASHTAGS));
        coOccurringTags.put("t", ascii(hashtags[tagPair % HASHTAGS]));
        coOccurringTags.put("count", referenceWithHashtag[tagPair]);
        manifest.put("coOccurringTags", coOccurringTags);

        int authorPair = top(authorWithReference, authorWithReference.length, 1).get(0);
        Map<String, Object> authorAndP = new LinkedHashMap<>();
        authorAndP.put("author", publicKey(authorPair / TRACKED_RANKS));
        authorAndP.put("p", publicKey(authorPair % TRACKED_RANKS));
        authorAndP.put("count", authorWithReference[authorPair]);
        manifest.put("authorAndP", authorAndP);

        List<String> known = new ArrayList<>();
        int knownCount = Math.min(hotCount, 200);
        for (int i = 0; i < knownCount; i++) {
            known.add(hotId((int) ((long) i * hotCount / knownCount)));
        }
        manifest.put("knownEventIds", known);
        return manifest;
    }

    private static Map<String, Object> distributions() {
        Map<String, Object> distributions = new LinkedHashMap<>();
        distributions.put("authors", "events / " + EVENTS_PER_AUTHOR + ", at least " + MIN_AUTHORS);
        distributions.put("authorActivity", "zipf: p(rank) ~ 1 / rank^" + AUTHOR_EXPONENT);
        distributions.put("kinds", "1 notes 57.5% (a fifth with 1-3 t), 7 reactions 25% (e, p), 6 reposts 5% (e, p, empty content), "
                + "1 replies 9.5% (e, p, half with 1-2 t), 0 profiles 0.5% plus the first event of " + FIRST_EVENT_PROFILE_SHARE
                + " of the authors, 3 follow lists 1%, 30023 long-form 1% (d out of 5 per author), 5 deletions 0.5% (1-3 e of own earlier notes); "
                + "first-event profiles reduce the other shares proportionally");
        distributions.put("createdAt", "linear over " + TIME_SPAN + " seconds ending at " + TIME_END
                + "; 88% backdated < 60 s, 10% exponentially (mean 1 h, max 7 d), 2% uniformly up to 30 d");
        distributions.put("eventReferences", HOT_REFERENCE_SHARE + " to one of the first min(65536, max(256, events / 50)) notes with p(rank) ~ 1 / rank^"
                + HOT_EXPONENT + ", others to one of the last " + RECENT_NOTES + " notes with age = window * u^3");
        distributions.put("pubkeyReferences", "the author of the referenced note; follow lists: 50 / u^0.75 entries (max " + MAX_FOLLOWS
                + ", max authors / 2), half by author activity, half uniform");
        distributions.put("hashtags", HASHTAGS + " values with p(rank) ~ 1 / rank^" + HASHTAG_EXPONENT);
        distributions.put("content", "notes 50-300 characters, long-form 500-3000, profiles a small JSON object, reactions mostly '+'");
        distributions.put("privateKeys", "sha256('nostr-store-benchmark:<seed>:<author rank>')");
        return distributions;
    }

    private List<String> spread(int from, int to, int max) {
        List<String> result = new ArrayList<>();
        int number = Math.min(max, to - from);
        for (int i = 0; i < number; i++) {
            int first = from + (int) ((long) i * (to - from) / number);
            int last = from + (int) ((long) (i + 1) * (to - from) / number);
            // prefer an author with notes or reposts, so feeds are not empty
            int chosen = first;
            for (int author = first; author < last; author++) {
                if (notesPerAuthor[author] > 0) {
                    chosen = author;
                    break;
                }
            }
            result.add(publicKey(chosen));
        }
        return result;
    }

    private static List<Integer> top(int[] values, int length, int number) {
        PriorityQueue<Integer> queue = new PriorityQueue<>(Comparator.<Integer>comparingInt(it -> values[it]).thenComparing(Comparator.reverseOrder()));
        for (int i = 0; i < length; i++) {
            if (queue.size() < number) {
                queue.add(i);
            } else if (values[i] > values[queue.peek()]) {
                queue.poll();
                queue.add(i);
            }
        }
        List<Integer> result = new ArrayList<>(queue);
        result.sort(Comparator.<Integer>comparingInt(it -> values[it]).reversed().thenComparing(Comparator.naturalOrder()));
        return result;
    }

    private String publicKey(int author) {
        return new String(publicKeysHex, author * 64, 64, StandardCharsets.US_ASCII);
    }

    private String hotId(int slot) {
        return new String(hotIdsHex, slot * 64, 64, StandardCharsets.US_ASCII);
    }

    private static String ascii(byte[] value) {
        return new String(value, StandardCharsets.US_ASCII);
    }

    private static byte[][] words(String words) {
        String[] parts = words.split(" ");
        byte[][] result = new byte[parts.length][];
        for (int i = 0; i < parts.length; i++) {
            result[i] = parts[i].getBytes(StandardCharsets.US_ASCII);
        }
        return result;
    }

    static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Draft(int author, long createdAt, int kind, byte[] id, byte[] tagsAndContent, int tagsLength) {
    }

    private record Signed(byte[] lines, int events) {
    }
}
