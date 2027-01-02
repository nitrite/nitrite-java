/*
 * Copyright (c) 2017-2021 Nitrite author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package org.dizitart.no2.transaction;

import org.dizitart.no2.Nitrite;
import org.dizitart.no2.NitriteConfig;
import org.dizitart.no2.collection.NitriteCollection;
import org.dizitart.no2.common.concurrent.LockService;
import org.dizitart.no2.common.module.NitriteModule;
import org.dizitart.no2.index.NitriteIndexer;
import org.dizitart.no2.index.NitriteTextIndexer;
import org.dizitart.no2.index.fulltext.Languages;
import org.dizitart.no2.index.fulltext.UniversalTextTokenizer;
import org.dizitart.no2.store.memory.InMemoryStore;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.dizitart.no2.collection.Document.createDocument;
import static org.dizitart.no2.filters.FluentFilter.where;
import static org.dizitart.no2.index.IndexOptions.indexOptions;
import static org.mockito.Mockito.*;

public class NitriteTransactionTest {
    @Test
    public void preservesTheConfiguredTextTokenizerInTheTransaction() {
        NitriteTextIndexer indexer = new NitriteTextIndexer(new UniversalTextTokenizer(Languages.French));
        try (Nitrite database = Nitrite.builder().loadModule(NitriteModule.module(indexer)).openOrCreate();
             Session session = database.createSession()) {
            NitriteCollection pages = database.getCollection("pages");
            pages.createIndex(indexOptions(indexer.getIndexType()), "text");
            pages.insert(createDocument("text", "the"));
            assertEquals(1L, pages.find(where("text").text("the")).size());

            Transaction transaction = session.beginTransaction();
            NitriteCollection transactional = transaction.getCollection("pages");
            assertEquals(1L, transactional.find(where("text").text("the")).size());
            transaction.rollback();
        }
    }

    @Test
    public void usesAnIndependentCustomTextIndexerInTheTransaction() {
        FrenchIndexer indexer = new FrenchIndexer();
        try (Nitrite database = Nitrite.builder().loadModule(NitriteModule.module(indexer)).openOrCreate();
             Session session = database.createSession()) {
            NitriteCollection pages = database.getCollection("pages");
            pages.createIndex(indexOptions(indexer.getIndexType()), "text");
            pages.insert(createDocument("text", "école"));
            Transaction transaction = session.beginTransaction();
            NitriteCollection transactional = transaction.getCollection("pages");
            assertEquals(1L, transactional.find(where("text").text("école")).size());
            transactional.insert(createDocument("text", "école française"));
            assertEquals(2L, transactional.find(where("text").text("école")).size());
            assertEquals(1L, pages.find(where("text").text("école")).size());
            transaction.rollback();
            assertEquals(1L, pages.find(where("text").text("école")).size());
        }
    }

    private static final class FrenchIndexer extends NitriteTextIndexer {
        FrenchIndexer() {
            super(new UniversalTextTokenizer(Languages.French));
        }

        @Override
        public String getIndexType() {
            return "Fulltext:french";
        }

        @Override
        public NitriteIndexer newTransactionalIndexer() {
            return new FrenchIndexer();
        }
    }

    @Test
    public void closesTheTransactionIndexerOnceAfterCommit() {
        TrackingIndexer child = new TrackingIndexer("tracking", type -> null);
        TrackingIndexer primary = new TrackingIndexer(child.getIndexType(), type -> child);
        try (Nitrite database = Nitrite.builder().loadModule(NitriteModule.module(primary)).openOrCreate();
             Session session = database.createSession();
             Transaction transaction = session.beginTransaction()) {
            transaction.commit();
            transaction.rollback();
            transaction.close();

            assertEquals(1, child.closeCount);
            assertEquals(0, primary.closeCount);
        }
        assertEquals(1, child.closeCount);
    }

    @Test
    public void closesCreatedTransactionIndexersWhenALaterFactoryFails() {
        IllegalStateException failure = new IllegalStateException("second factory failed");
        AtomicReference<TrackingIndexer> created = new AtomicReference<>();
        Function<String, NitriteIndexer> factory = type -> {
            if (created.get() != null) {
                throw failure;
            }
            TrackingIndexer child = new TrackingIndexer(type, ignored -> null);
            created.set(child);
            return child;
        };
        TrackingIndexer first = new TrackingIndexer("first", factory);
        TrackingIndexer second = new TrackingIndexer("second", factory);
        try (Nitrite database = Nitrite.builder().loadModule(NitriteModule.module(first, second)).openOrCreate();
             Session session = database.createSession()) {
            assertSame(failure, assertThrows(IllegalStateException.class, session::beginTransaction));
            assertEquals(1, created.get().closeCount);
            assertEquals(0, first.closeCount);
            assertEquals(0, second.closeCount);
        }
    }

    private static final class TrackingIndexer extends NitriteTextIndexer {
        private final String type;
        private final Function<String, NitriteIndexer> transactionFactory;
        private int closeCount;

        private TrackingIndexer(String type, Function<String, NitriteIndexer> transactionFactory) {
            this.type = type;
            this.transactionFactory = transactionFactory;
        }

        @Override
        public String getIndexType() {
            return type;
        }

        @Override
        public NitriteIndexer newTransactionalIndexer() {
            return transactionFactory.apply(type);
        }

        @Override
        public void close() {
            closeCount++;
            super.close();
        }
    }

    @Test
    public void testConstructor() {
        Nitrite nitrite = mock(Nitrite.class);
        when(nitrite.getConfig()).thenReturn(new NitriteConfig());
        doReturn(new TransactionStore<>(new InMemoryStore())).when(nitrite).getStore();
        assertEquals(TransactionState.Active, (new NitriteTransaction(nitrite, new LockService())).getState());
        verify(nitrite).getConfig();
        verify(nitrite).getStore();
    }
}

