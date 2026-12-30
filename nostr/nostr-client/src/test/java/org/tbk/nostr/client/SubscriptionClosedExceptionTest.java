package org.tbk.nostr.client;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.SubscriptionId;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class SubscriptionClosedExceptionTest {

    @Test
    void itShouldBeSerializable() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(new SubscriptionClosedException(SubscriptionId.of("sub"), "auth-required: log in"));
        }

        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            SubscriptionClosedException read = (SubscriptionClosedException) input.readObject();
            assertThat(read.getSubscriptionId(), is(SubscriptionId.of("sub")));
            assertThat(read.getPrefix(), is("auth-required"));
        }
    }
}
