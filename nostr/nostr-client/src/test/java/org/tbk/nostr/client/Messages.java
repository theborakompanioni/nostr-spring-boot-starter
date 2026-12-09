package org.tbk.nostr.client;

import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.util.MoreEvents;

/**
 * Factory methods for the messages used in tests.
 */
final class Messages {

    private Messages() {
        throw new UnsupportedOperationException();
    }

    // the client does not interpret filters: an empty one keeps the tests independent of the filter model
    static ReqRequest req(String id) {
        return ReqRequest.newBuilder()
                .setId(id)
                .addFilters(Filter.getDefaultInstance())
                .build();
    }

    static Event note(String content) {
        return MoreEvents.createFinalizedTextNote(SimpleSigner.random(), content);
    }

    static Response event(String subscriptionId, Event event) {
        return Response.newBuilder().setEvent(EventResponse.newBuilder()
                .setSubscriptionId(subscriptionId)
                .setEvent(event)).build();
    }

    static Response eose(String subscriptionId) {
        return Response.newBuilder().setEose(EoseResponse.newBuilder()
                .setSubscriptionId(subscriptionId)).build();
    }

    static Response closed(String subscriptionId, String message) {
        return Response.newBuilder().setClosed(ClosedResponse.newBuilder()
                .setSubscriptionId(subscriptionId)
                .setMessage(message)).build();
    }

    static Response count(String subscriptionId, long count) {
        return Response.newBuilder().setCount(CountResponse.newBuilder()
                .setSubscriptionId(subscriptionId)
                .setResult(CountResult.newBuilder().setCount(count))).build();
    }

    static Response ok(Event event, boolean success, String message) {
        return Response.newBuilder().setOk(OkResponse.newBuilder()
                .setEventId(event.getId())
                .setSuccess(success)
                .setMessage(message)).build();
    }

    static Response notice(String message) {
        return Response.newBuilder().setNotice(NoticeResponse.newBuilder()
                .setMessage(message)).build();
    }

    static Response auth(String challenge) {
        return Response.newBuilder().setAuth(AuthResponse.newBuilder()
                .setChallenge(challenge)).build();
    }
}
