package org.dizitart.no2.rocksdb.formatter;

import com.esotericsoftware.kryo.kryo5.KryoException;
import org.dizitart.no2.collection.Document;
import org.junit.Test;

import java.io.Serializable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class KryoObjectFormatterTest {

    @Test
    public void restoresAnExplicitlyAllowedValueWithoutANoArgumentConstructor() {
        Document document = Document.createDocument("value", new ConstructorOnlyValue("stored"));
        KryoObjectFormatter defaults = new KryoObjectFormatter();
        byte[] existing = defaults.encode(document);
        KryoObjectFormatter formatter = new KryoObjectFormatter(ConstructorOnlyValue.class.getName());
        ConstructorOnlyValue decoded = formatter.decode(existing, document.getClass())
            .get("value", ConstructorOnlyValue.class);
        assertEquals("stored", decoded.value);
        KryoException rejected = assertThrows(KryoException.class, () -> defaults.decode(existing, document.getClass()));
        assertTrue(rejected.getMessage().contains("missing no-arg constructor"));

        KryoObjectFormatter unrelated = new KryoObjectFormatter("com.example.Unrelated");
        KryoException unmatched = assertThrows(KryoException.class, () -> unrelated.decode(existing, document.getClass()));
        assertTrue(unmatched.getMessage().contains("missing no-arg constructor"));
    }

    @Test
    public void runsTheNoArgumentConstructorForAnExplicitlyAllowedValue() {
        Document document = Document.createDocument("value", new InitializedValue());
        KryoObjectFormatter formatter = new KryoObjectFormatter(InitializedValue.class.getName());
        byte[] existing = formatter.encode(document);

        InitializedValue decoded = formatter.decode(existing, document.getClass()).get("value", InitializedValue.class);
        assertEquals("initialized", decoded.transientValue);
    }

    private static final class InitializedValue implements Serializable {
        private transient String transientValue = "initialized";
    }

    private static final class ConstructorOnlyValue implements Serializable {
        private final String value;

        private ConstructorOnlyValue(String value) {
            this.value = value;
        }
    }

    @Test
    public void testEncode() {
        assertEquals(6, (new KryoObjectFormatter()).<Object>encode("object").length);
        assertEquals(1, (new KryoObjectFormatter()).encode(null).length);
    }

    @Test
    public void testEncodeKey() {
        assertEquals(1, (new KryoObjectFormatter()).encodeKey(null).length);
        assertEquals(6, (new KryoObjectFormatter()).<Object>encodeKey("object").length);
    }
}

