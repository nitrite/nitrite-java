/*
 * Copyright (c) 2019-2020. Nitrite author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.dizitart.no2.rocksdb.formatter;


import com.esotericsoftware.kryo.kryo5.Kryo;
import com.esotericsoftware.kryo.kryo5.KryoException;
import com.esotericsoftware.kryo.kryo5.Serializer;
import com.esotericsoftware.kryo.kryo5.io.Input;
import com.esotericsoftware.kryo.kryo5.io.Output;
import com.esotericsoftware.kryo.kryo5.objenesis.instantiator.ObjectInstantiator;
import com.esotericsoftware.kryo.kryo5.objenesis.instantiator.sun.UnsafeFactoryInstantiator;
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.InstantiatorStrategy;
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy;
import com.esotericsoftware.kryo.kryo5.util.DefaultClassResolver;
import com.esotericsoftware.kryo.kryo5.util.DefaultInstantiatorStrategy;
import lombok.extern.slf4j.Slf4j;
import org.dizitart.no2.common.util.ObjectUtils;
import org.dizitart.no2.exceptions.NitriteIOException;
import org.dizitart.no2.exceptions.NitriteSecurityException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.dizitart.no2.rocksdb.Constants.DB_NULL;

/**
 * @since 4.0
 * @author Anindya Chatterjee
 */
@Slf4j(topic = "nitrite-rocksdb")
public class KryoObjectFormatter implements ObjectFormatter {
    private final Kryo kryo;
    private final Map<Class<?>, KryoKeySerializer<?>> keySerializerRegistry;

    /**
     * Creates a formatter that reads only registered classes and, by name,
     * nitrite, JDK and kotlin collection classes (CWE-502).
     */
    public KryoObjectFormatter() {
        this(null);
    }

    /**
     * Creates a formatter that also reads the given unregistered classes by name.
     * Classes registered with {@link #registerSerializer(Class, Serializer)} are always readable.
     * Classes explicitly matched by the supplied patterns can be restored even when they lack
     * a no-argument constructor. Only supply patterns for trusted classes.
     * In a native image, register eligible no-argument constructors for reflective invocation
     * in the application's reachability metadata.
     *
     * @param allowedClasses extra ';'-separated patterns: {@code com.example.**} (package
     *                       and sub-packages), {@code com.example.*} (package) or a class name;
     *                       may be null
     * @since 5.4.2
     */
    public KryoObjectFormatter(String allowedClasses) {
        // a class stored by name in the file is checked before it is loaded, so a crafted
        // database cannot make kryo instantiate an arbitrary class on the classpath
        this.kryo = new Kryo(new DefaultClassResolver() {
            @Override
            protected Class<?> getTypeByName(String className) {
                if (!ObjectUtils.isClassAllowed(className, allowedClasses)) {
                    throw new NitriteSecurityException("Class " + className + " is not allowed to be "
                        + "deserialized from the database. If it is trusted, allow it with "
                        + "new KryoObjectFormatter(\"" + className + "\") or register a serializer for it");
                }
                return super.getTypeByName(className);
            }
        }, null);
        this.keySerializerRegistry = new HashMap<>();
        kryo.setRegistrationRequired(false);
        if (allowedClasses != null && !allowedClasses.isEmpty()) {
            InstantiatorStrategy standard = kryo.getInstantiatorStrategy();
            StdInstantiatorStrategy withoutConstructor = new StdInstantiatorStrategy();
            InstantiatorStrategy withFallback = new DefaultInstantiatorStrategy(new InstantiatorStrategy() {
                @Override
                public <T> ObjectInstantiator<T> newInstantiatorOf(Class<T> type) {
                    return ObjectUtils.matchesClassPatterns(type.getName(), allowedClasses)
                        ? withoutConstructor.newInstantiatorOf(type) : standard.newInstantiatorOf(type);
                }
            });
            if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
                // ReflectASM defines constructor accessor classes at runtime.
                kryo.setInstantiatorStrategy(new InstantiatorStrategy() {
                    @Override
                    public <T> ObjectInstantiator<T> newInstantiatorOf(Class<T> type) {
                        return ObjectUtils.matchesClassPatterns(type.getName(), allowedClasses)
                            ? nativeImageInstantiator(type) : standard.newInstantiatorOf(type);
                    }
                });
            } else {
                kryo.setInstantiatorStrategy(withFallback);
            }
        }
        registerInternalSerializers();
    }

    private static <T> ObjectInstantiator<T> nativeImageInstantiator(Class<T> type) {
        Constructor<T> constructor;
        try {
            constructor = type.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            return new UnsafeFactoryInstantiator<>(type);
        }
        constructor.setAccessible(true);
        return () -> {
            try {
                return constructor.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new KryoException("Error constructing " + type.getName(), e);
            }
        };
    }

    @Override
    public <T> byte[] encode(T object) {
        if (object == null) return DB_NULL;

        try(ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream()) {
            try (Output output = new Output(byteArrayOutputStream)) {
                synchronized (kryo) {
                    kryo.writeObject(output, object);
                }
            }
            return byteArrayOutputStream.toByteArray();
        } catch (IOException e) {
            throw new NitriteIOException("Failed to close output stream", e);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> byte[] encodeKey(T object) {
        if (object == null) return DB_NULL;

        Class<?> clazz = object.getClass();
        KryoKeySerializer<T> serializer = (KryoKeySerializer<T>) keySerializerRegistry.get(clazz);
        if (serializer == null) {
            return encode(object);
        }

        try(ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream()) {
            try (Output output = new Output(byteArrayOutputStream)) {
                serializer.writeKey(kryo, output, object);
            }
            return byteArrayOutputStream.toByteArray();
        } catch (IOException e) {
            throw new NitriteIOException("Failed to close output stream", e);
        }
    }

    @Override
    public <T> T decode(byte[] bytes, Class<T> type) {
        if (Arrays.equals(bytes, DB_NULL)) return null;

        try (Input input = new Input(bytes, 0, bytes.length)) {
            synchronized (kryo) {
                return kryo.readObject(input, type);
            }
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T decodeKey(byte[] bytes, Class<T> type) {
        if (Arrays.equals(bytes, DB_NULL)) return null;

        KryoKeySerializer<T> serializer = (KryoKeySerializer<T>) keySerializerRegistry.get(type);
        if (serializer == null) {
            return decode(bytes, type);
        }

        try(ByteArrayInputStream byteArrayInputStream = new ByteArrayInputStream(bytes)) {
            try (Input input = new Input(byteArrayInputStream)) {
                return serializer.readKey(kryo, input, type);
            }
        } catch (IOException e) {
            throw new NitriteIOException("Failed to close output stream", e);
        }
    }

    public void registerSerializer(Class<?> type, Serializer<?> serializer) {
        if (serializer instanceof KryoKeySerializer) {
            KryoKeySerializer<?> kryoKeySerializer = (KryoKeySerializer<?>) serializer;
            if (kryoKeySerializer.registerToKryo()) {
                kryo.register(type, serializer);
            }
            keySerializerRegistry.put(type, kryoKeySerializer);
        } else {
            kryo.register(type, serializer);
        }
    }

    private void registerInternalSerializers() {
        try {
            NitriteSerializers.registerAll(this);
            DefaultJavaSerializers.registerAll(this);
            DefaultTimeKeySerializers.registerAll(this);
        } catch (Exception e) {
            log.error("Error while registering default serializers", e);
            throw new NitriteIOException("Failed to register default serializers", e);
        }
    }
}
