/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.search.internal;

import org.apache.lucene.search.BulkScorer;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.LeafCollector;
import org.apache.lucene.search.Scorable;
import org.apache.lucene.util.Bits;
import org.opensearch.search.query.QueryPhase;
import org.opensearch.test.OpenSearchTestCase;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class CancellableBulkScorerTests extends OpenSearchTestCase {

    public void testMatchesAreCollectedBeforeTheFirstCheck() throws IOException {
        List<Integer> collected = new ArrayList<>();
        CancellableBulkScorer scorer = new CancellableBulkScorer(
            scorerOf(0, 5000, 100_000),
            () -> { throw new QueryPhase.TimeExceededException(); }
        );

        expectThrows(
            QueryPhase.TimeExceededException.class,
            () -> scorer.score(collectInto(collected), null, 0, DocIdSetIterator.NO_MORE_DOCS)
        );

        assertEquals(List.of(0, 5000, 100_000), collected);
    }

    public void testSmallScorerHonoursTheRequestedRange() throws IOException {
        List<Integer> collected = new ArrayList<>();
        CancellableBulkScorer scorer = new CancellableBulkScorer(scorerOf(5, 50, 500), () -> {});

        int next = scorer.score(collectInto(collected), null, 10, 100);

        assertEquals(List.of(50), collected);
        assertEquals(500, next);
    }

    public void testLargeScorerCollectsOneWindowBeforeTheFirstCheck() throws IOException {
        int[] docs = everyOtherDocUpTo(20_000);
        List<Integer> collected = new ArrayList<>();
        CancellableBulkScorer scorer = new CancellableBulkScorer(scorerOf(docs), () -> { throw new QueryPhase.TimeExceededException(); });

        expectThrows(QueryPhase.TimeExceededException.class, () -> scorer.score(collectInto(collected), null, 0, 20_000));

        assertEquals(4096 / 2, collected.size());
        assertEquals(4094, (int) collected.get(collected.size() - 1));
    }

    public void testCheckRunsBetweenWindows() throws IOException {
        int[] docs = everyOtherDocUpTo(20_000);
        List<Integer> collected = new ArrayList<>();
        AtomicInteger checks = new AtomicInteger();
        CancellableBulkScorer scorer = new CancellableBulkScorer(scorerOf(docs), () -> {
            if (checks.incrementAndGet() == 2) {
                throw new QueryPhase.TimeExceededException();
            }
        });

        expectThrows(QueryPhase.TimeExceededException.class, () -> scorer.score(collectInto(collected), null, 0, 20_000));

        // first window is 4096 docs, second is 8192
        assertEquals((4096 + 8192) / 2, collected.size());
    }

    public void testWithoutCancellationEverythingIsCollected() throws IOException {
        int[] docs = everyOtherDocUpTo(20_000);
        List<Integer> collected = new ArrayList<>();
        AtomicInteger checks = new AtomicInteger();
        CancellableBulkScorer scorer = new CancellableBulkScorer(scorerOf(docs), checks::incrementAndGet);

        int next = scorer.score(collectInto(collected), null, 0, 20_000);

        assertEquals(docs.length, collected.size());
        assertEquals(DocIdSetIterator.NO_MORE_DOCS, next);
        assertEquals(3, checks.get());
    }

    private static int[] everyOtherDocUpTo(int maxDoc) {
        int[] docs = new int[maxDoc / 2];
        for (int i = 0; i < docs.length; i++) {
            docs[i] = 2 * i;
        }
        return docs;
    }

    private static BulkScorer scorerOf(int... docs) {
        return new BulkScorer() {
            private int i = 0;

            @Override
            public int score(LeafCollector collector, Bits acceptDocs, int min, int max) throws IOException {
                while (i < docs.length && docs[i] < min) {
                    i++;
                }
                while (i < docs.length && docs[i] < max) {
                    collector.collect(docs[i++]);
                }
                return i < docs.length ? docs[i] : DocIdSetIterator.NO_MORE_DOCS;
            }

            @Override
            public long cost() {
                return docs.length;
            }
        };
    }

    private static LeafCollector collectInto(List<Integer> collected) {
        return new LeafCollector() {
            @Override
            public void setScorer(Scorable scorer) {}

            @Override
            public void collect(int doc) {
                collected.add(doc);
            }
        };
    }
}
