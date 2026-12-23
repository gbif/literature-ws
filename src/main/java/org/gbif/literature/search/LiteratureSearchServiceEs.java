/*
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
package org.gbif.literature.search;

import java.util.ArrayList;

import org.gbif.api.model.literature.search.LiteratureSearchParameter;
import org.gbif.api.model.literature.search.LiteratureSearchRequest;
import org.gbif.api.model.literature.search.LiteratureSearchResult;
import org.gbif.literature.config.EsClientConfigProperties;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch.core.SearchRequest;

@Service
public class LiteratureSearchServiceEs implements LiteratureSearchService {

  private final ElasticsearchClient elasticsearchClient;
  private final LiteratureEsResponseParser esResponseParser;
  private final EsSearchRequestBuilder<LiteratureSearchParameter> esSearchRequestBuilder;
  private final String index;
  // Must not be greater than the index setting index.max_result_window
  private final int maxResultWindow;

  public LiteratureSearchServiceEs(
      EsClientConfigProperties esClientConfigProperties,
      ElasticsearchClient elasticsearchClient,
      SearchResultConverter<LiteratureSearchResult> searchResultConverter,
      EsSearchRequestBuilder<LiteratureSearchParameter> esSearchRequestBuilder,
      EsFieldMapper<LiteratureSearchParameter> esFieldMapper) {
    if (esClientConfigProperties.getMaxResultWindow() < 1) {
      throw new IllegalArgumentException("elasticsearch.maxResultWindow must be at least 1");
    }
    this.index = esClientConfigProperties.getIndex();
    this.maxResultWindow = esClientConfigProperties.getMaxResultWindow();
    this.elasticsearchClient = elasticsearchClient;
    this.esResponseParser = new LiteratureEsResponseParser(searchResultConverter, esFieldMapper);
    this.esSearchRequestBuilder = esSearchRequestBuilder;
  }

  @Override
  public org.gbif.api.model.common.search.SearchResponse<LiteratureSearchResult, LiteratureSearchParameter> search(
      LiteratureSearchRequest literatureSearchRequest) {
    return searchInternal(literatureSearchRequest);
  }

  private org.gbif.api.model.common.search.SearchResponse<LiteratureSearchResult, LiteratureSearchParameter> searchInternal(
      LiteratureSearchRequest literatureSearchRequest) {
    checkResultWindow(literatureSearchRequest);

    try {
      SearchRequest searchRequest =
          esSearchRequestBuilder.buildSearchRequest(literatureSearchRequest, index);
      co.elastic.clients.elasticsearch.core.SearchResponse<Object> esResponse =
          elasticsearchClient.search(searchRequest, Object.class);

      return esResponseParser.buildSearchResponse(esResponse, literatureSearchRequest);
    } catch (IOException ex) {
      throw new RuntimeException(ex);
    }
  }

  /** Rejects requests that page beyond the max result window, mapped to a 400 response. */
  private void checkResultWindow(LiteratureSearchRequest literatureSearchRequest) {
    long offset = literatureSearchRequest.getOffset();
    long limit = literatureSearchRequest.getLimit();
    // Same as offset + limit > maxResultWindow, but can't overflow with a very large offset
    if (offset > maxResultWindow - limit) {
      throw new IllegalArgumentException(
          "Max offset exceeded: offset + limit must not be greater than "
              + maxResultWindow
              + " (was "
              + offset
              + " + "
              + limit
              + "). Narrow the search with filters, or export the search results with"
              + " /literature/export.");
    }
  }

  @Override
  public Optional<LiteratureSearchResult> get(Object identifier) {
    SearchRequest getByIdRequest = esSearchRequestBuilder.buildGetRequest(identifier, index);
    try {
      co.elastic.clients.elasticsearch.core.SearchResponse<Object> esResponse =
          elasticsearchClient.search(getByIdRequest, Object.class);
      return esResponseParser.buildGetResponse(esResponse);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  public ExportPageResult exportSearch(
      LiteratureSearchRequest literatureSearchRequest,
      List<FieldValue> searchAfter,
      String pitId)
      throws IOException {

    SearchRequest searchRequest =
        esSearchRequestBuilder.buildExportSearchRequest(
            literatureSearchRequest, index, pitId, searchAfter);
    co.elastic.clients.elasticsearch.core.SearchResponse<Object> esResponse =
        elasticsearchClient.search(searchRequest, Object.class);

    var page = esResponseParser.buildExportSearchResponse(esResponse, literatureSearchRequest);
    String nextPitId = esResponse.pitId() != null ? esResponse.pitId() : pitId;
    List<FieldValue> nextSearchAfter = extractSearchAfter(esResponse);

    return new ExportPageResult(page, nextPitId, nextSearchAfter);
  }

  private static List<FieldValue> extractSearchAfter(
      co.elastic.clients.elasticsearch.core.SearchResponse<Object> esResponse) {
    var hits = esResponse.hits().hits();
    if (hits.isEmpty()) {
      return new ArrayList<>();
    }
    List<FieldValue> sortValues = hits.get(hits.size() - 1).sort();
    return sortValues == null || sortValues.isEmpty() ? null : sortValues;
  }
}
