package org.tbk.nostr.relay.plugin.allowlist.db.domain;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jmolecules.ddd.annotation.Service;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.repository.query.FluentQuery;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class AllowlistEntryService {

    @NonNull
    private final AllowlistEntries entries;

    public boolean hasEntries() {
        return !entries.isEmpty();
    }

    public void create(XonlyPublicKey publicKey) {
        AllowlistEntry entry = new AllowlistEntry(publicKey);
        entries.save(entry);
    }

    public Page<AllowlistEntry> findByPubkey(XonlyPublicKey publicKey) {
        return entries.findByPubkey(publicKey, PageRequest.ofSize(1));
    }

    public Optional<AllowlistEntry> findFirstByPubkey(XonlyPublicKey publicKey) {
        // do not use a `Page` here, as it issues an additional "count" query when an entry exists
        return entries.findBy(AllowlistEntrySpecifications.hasPubkey(publicKey), FluentQuery.FetchableFluentQuery::first);
    }

    public Optional<AllowlistEntry> findFirstNotExpiredByPubkey(XonlyPublicKey publicKey, Instant now) {
        return entries.findBy(AllowlistEntrySpecifications.hasPubkey(publicKey)
                .and(AllowlistEntrySpecifications.isNotExpired(now)), FluentQuery.FetchableFluentQuery::first);
    }

    public void remove(XonlyPublicKey publicKey) {
        entries.delete(AllowlistEntrySpecifications.deleteByPubkey(publicKey));
    }
}
