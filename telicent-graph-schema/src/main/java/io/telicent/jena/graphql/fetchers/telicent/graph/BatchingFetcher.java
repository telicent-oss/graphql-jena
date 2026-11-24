/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package io.telicent.jena.graphql.fetchers.telicent.graph;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.telicent.jena.graphql.access.GraphAccessLoaders;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Runs a paging fetcher batched through the request's {@link GraphAccessLoaders} when the request has them, and
 * exactly as before when it does not
 * <p>
 * A request has loaders only when its dataset offers a {@link io.telicent.jena.graphql.access.GraphAccess}, so for any
 * other dataset this calls the wrapped fetcher's {@link AbstractPagingFetcher#get(DataFetchingEnvironment)} and nothing
 * else changes.
 * </p>
 *
 * @param <TOutput> Output type of the wrapped fetcher
 */
@SuppressWarnings("java:S119")
public final class BatchingFetcher<TOutput> implements DataFetcher<Object> {

    private final AbstractPagingFetcher<?, ?, TOutput> fetcher;

    /**
     * Wraps a fetcher
     *
     * @param fetcher Fetcher
     */
    public BatchingFetcher(AbstractPagingFetcher<?, ?, TOutput> fetcher) {
        this.fetcher = Objects.requireNonNull(fetcher, "Fetcher cannot be null");
    }

    /**
     * Gets the wrapped fetcher
     *
     * @return Fetcher
     */
    public AbstractPagingFetcher<?, ?, TOutput> getFetcher() {
        return this.fetcher;
    }

    @Override
    public Object get(DataFetchingEnvironment environment) throws Exception {
        GraphAccessLoaders loaders = GraphAccessLoaders.of(environment);
        if (loaders != null) {
            CompletableFuture<TOutput> batched = this.fetcher.fetchBatched(environment, loaders);
            if (batched != null) {
                return batched;
            }
        }
        return this.fetcher.get(environment);
    }
}
