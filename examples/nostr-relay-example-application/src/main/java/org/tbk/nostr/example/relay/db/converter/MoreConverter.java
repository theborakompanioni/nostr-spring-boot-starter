package org.tbk.nostr.example.relay.db.converter;


import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.time.Instant;
import java.util.HexFormat;

public final class MoreConverter {

    private MoreConverter() {
        throw new UnsupportedOperationException();
    }

    @Converter
    public static final class InstantToMilliSecondsConverter implements AttributeConverter<Instant, Long> {

        @Override
        public Long convertToDatabaseColumn(Instant attribute) {
            return attribute == null ? null : attribute.toEpochMilli();
        }

        @Override
        public Instant convertToEntityAttribute(Long dbData) {
            return dbData == null ? null : Instant.ofEpochMilli(dbData);
        }
    }

    @Converter
    public static final class InstantToSecondsConverter implements AttributeConverter<Instant, Long> {

        @Override
        public Long convertToDatabaseColumn(Instant attribute) {
            return attribute == null ? null : attribute.getEpochSecond();
        }

        @Override
        public Instant convertToEntityAttribute(Long dbData) {
            return dbData == null ? null : Instant.ofEpochSecond(dbData);
        }
    }

    /**
     * Stores hex strings (e.g. event ids and public keys) as bytes: half the size of their hex representation (in the
     * table and in every index containing them), compared byte by byte instead of by collation. Byte order equals the
     * lexical order of the lowercase hex representation, i.e. ordering by these columns is unaffected.
     */
    @Converter
    public static final class HexToBytesConverter implements AttributeConverter<String, byte[]> {

        @Override
        public byte[] convertToDatabaseColumn(String attribute) {
            return attribute == null ? null : HexFormat.of().parseHex(attribute);
        }

        @Override
        public String convertToEntityAttribute(byte[] dbData) {
            return dbData == null ? null : HexFormat.of().formatHex(dbData);
        }
    }
}
