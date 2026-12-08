package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Response;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface NostrRequestContext {

    NostrWebSocketSession getSession();

    boolean add(Response message);

    /**
     * Returns the ids of all subscriptions a {@code CLOSED} message has been added for while handling the current
     * request, i.e. the subscriptions the relay refused (or ended).
     *
     * @return the ids of all subscriptions a {@code CLOSED} message has been added for
     */
    Set<String> getClosedSubscriptionIds();

    /**
     * Returns whether a {@code CLOSED} message for the given subscription has been added while handling the current
     * request, i.e. whether the relay refused (or ended) the subscription.
     *
     * @param subscriptionId the subscription id
     * @return {@code true} if a {@code CLOSED} message for the subscription has been added
     */
    default boolean isSubscriptionClosed(String subscriptionId) {
        return getClosedSubscriptionIds().contains(subscriptionId);
    }

    void setHandledEvent(Event event);

    /**
     * Marks the handled event as not (or not anymore) stored, e.g. if it has been deleted after it has been stored,
     * because a deletion request has been stored concurrently: it must not be passed on to subscribers.
     */
    default void clearHandledEvent() {
        setHandledEvent(null);
    }

    Optional<Event> getHandledEvent();

    Optional<String> getAuthenticationChallenge();

    void setAuthenticationChallenge(String challenge);

    default boolean isAuthenticated() {
        return !getAuthentications().isEmpty();
    }

    /**
     * Returns whether a principal with the given name (e.g. a hex encoded public key) has been authenticated.
     *
     * @param name the name of the principal
     * @return {@code true} if a principal with the given name has been authenticated
     */
    default boolean isAuthenticated(String name) {
        return getAuthentications().stream().anyMatch(it -> name.equals(it.getName()));
    }

    /**
     * @return the most recently authenticated principal
     */
    default Optional<Principal> getAuthentication() {
        List<Principal> authentications = getAuthentications();
        return authentications.isEmpty() ? Optional.empty() : Optional.of(authentications.getLast());
    }

    /**
     * Returns all authenticated principals: clients may authenticate multiple public keys (NIP-42).
     *
     * @return all authenticated principals (in order of authentication)
     */
    List<Principal> getAuthentications();

    /**
     * Adds an authenticated principal. Principals authenticated before stay authenticated.
     *
     * @param principal the authenticated principal
     */
    void addAuthentication(Principal principal);

    void clearAuthentication();
}
