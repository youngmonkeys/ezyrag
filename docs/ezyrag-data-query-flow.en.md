EzyRAG receives a question, converts it into a vector, finds the nearest chunks in a vector store, and retrieves their full content from the application database. The resulting knowledge data can then be used by EzyAI or another AI component to generate an answer.

# Query flow overview

```mermaid
flowchart LR
    USER["Question"] --> SELECT["Select vector service<br/>and collection"]
    SELECT --> PROCESS["Preprocess query"]
    PROCESS --> EMBED["Generate embedding"]
    EMBED --> SEARCH["Run vector search"]
    SEARCH --> IDS["Chunk ID, similarity score,<br/>and payload"]
    IDS --> RETRIEVE["Load chunks and metadata<br/>from the database"]
    RETRIEVE --> BUILD["Build knowledge data"]
    BUILD --> AI["EzyAI or<br/>another AI application"]
```

This flow covers only the retrieval part of Retrieval-Augmented Generation. EzyRAG does not call a language model to generate the final answer.

# Selecting a collection

Each query needs a vector database service and the collection to search. The application may supply both through query parameters. When either value is absent, EzyRAG uses the default vector database service and then that service's default collection.

Once the service and collection names are known, the system loads the collection definition from the application database. This definition includes its name, an optional connection URL override, and vector size.

If a default is missing or the selected collection cannot be found, the knowledge source returns an empty list. The collection's active status is not currently checked during search.

# Preprocessing the question

The question passes through a chain of query processors before it is embedded. Processors are registered in the dependency container and run sequentially.

The default processor trims leading and trailing whitespace and replaces consecutive whitespace characters with a single space. For example:

```text
"  what is the   return\npolicy?  "
```

becomes:

```text
"what is the return policy?"
```

Each processor receives the output of the preceding processor. This design allows applications to add spelling correction, keyword normalization, query expansion, or language conversion without modifying the main pipeline.

EzyRAG does not reject an empty query at this stage. Empty or whitespace-only input can still be sent to the embedding service.

# Generating the query embedding

After preprocessing, the query is sent to the configured embedding service. The embedding request contains the processed text, a text data type, and the vector size defined by the collection.

Using the collection's vector size makes the query vector dimensionally compatible with the indexed chunk vectors. The current embedding implementation accepts text only; non-string data and unsupported content types are rejected.

The pipeline does not verify that the current embedding model is the same model used during indexing. Queries and indexed data must use models with compatible vector spaces. Matching dimensions alone does not guarantee meaningful search results.

# Searching the vector database

The query vector is sent to the vector database adapter with the collection name and result limit. EzyRAG currently supports EzyVector and Qdrant. Both adapters convert their responses into a common result model:

```json
{
  "chunkId": 456,
  "score": 0.87,
  "payload": {
    "sourceType": "post",
    "sourceId": 123,
    "chunkIndex": 2
  }
}
```

In this model:

- `chunkId` identifies the chunk in the application database.
- `score` is the similarity score returned by the vector database.
- `payload` contains minimal source and chunk-position information.

The requested limit is passed directly to the vector database. The current flow does not apply a minimum score threshold, metadata filters, hybrid search, reranking, or source-level deduplication.

# Retrieving chunk content

The vector store provides identifiers, scores, and minimal payloads rather than the full content. The data retriever extracts the `chunkId` values, loads the matching chunks and metadata from the application database, and combines them into intermediate RAG documents.

```mermaid
flowchart TB
    VECTOR["Vector results"] --> CHUNK_IDS["Chunk IDs"]
    CHUNK_IDS --> CONTENT["Load chunk content"]
    CHUNK_IDS --> META["Load metadata"]
    CONTENT --> DOCUMENT["RAG document"]
    META --> DOCUMENT
```

Using the same ID for the chunk record and vector point removes the need for an additional mapping table. However, similarity scores and vector payloads are not carried into the default intermediate documents.

Loading records by a set of IDs also does not explicitly guarantee preservation of the vector ranking. If the repository does not preserve the input ID order, the returned document order may differ from the similarity-score order.

# Building knowledge data

The knowledge builder converts RAG documents into the structure expected by EzyAI. A result can contain the source ID and type, title, slug, chunk content, excerpt, data URL, and product information when available.

Each vector match becomes a separate knowledge item. The semantic-search pipeline does not merge chunks from the same source. This differs from direct lookup by source ID or code, where all chunks for a source can be loaded and joined in order.

# Integration with EzyAI

During a chat flow, EzyAI calls the EzyRAG knowledge source with a question, search parameters, and result limit.

```mermaid
sequenceDiagram
    participant U as User
    participant AI as EzyAI
    participant R as EzyRAG
    participant E as Embedding service
    participant V as Vector database
    participant D as Application database

    U->>AI: Submit a question
    AI->>R: Search for knowledge
    R->>R: Select collection and preprocess query
    R->>E: Generate embedding
    E-->>R: Query vector
    R->>V: Search with the requested limit
    V-->>R: Chunk IDs, scores, and payloads
    R->>D: Load chunks and metadata
    D-->>R: Full content
    R-->>AI: Knowledge data list
    AI-->>U: Generate a context-aware answer
```

If the search fails, the knowledge-source integration logs a warning and returns an empty list. The chat flow can continue, but the language model receives no EzyRAG context. When the SDK is called directly, errors from the embedding provider, vector database, or configuration may instead propagate to the caller.

# Direct source lookup

Besides semantic search, EzyRAG can retrieve knowledge directly by source type and a list of IDs, a single ID, a slug, or a product code. This path does not create an embedding or query the vector database:

```text
Source type + ID or code
→ find chunks in the application database
→ load metadata
→ merge chunks belonging to the same source
→ build knowledge data
```

When a source has multiple chunks, their content is joined with two newline characters. Descriptive fields in the merged result come from the first chunk. This is identifier-based retrieval, not semantic search.

# Configuration and extensibility

The main stages are exposed through interfaces and managers: query processors, embedding services, vector database adapters, data retrievers, and knowledge data builders. Applications can add implementations without modifying the central coordinator.

Implementations are discovered through the dependency container and selected by configured name. A query cannot continue when a configured name does not resolve to a registered implementation.

# Security and responsibility boundaries

API keys for the embedding provider and vector databases are loaded from runtime configuration. These values should never be included in query content, metadata, or source code.

The core pipeline does not authenticate users or authorize access to individual chunks. Authentication, collection authorization, and data-access restrictions must be enforced by the web, socket, or calling application layer.

This is especially important in multi-tenant systems. If multiple user groups share a collection, semantic search may return a chunk the caller is not allowed to view because the current vector query does not include an authorization filter.

# Important limitations

- The vector database service used for the search comes from shared runtime configuration. The selected collection must belong to that backend.
- Collection active status is not checked before searching.
- Empty queries and invalid result limits are not validated by the pipeline.
- There is no score threshold, metadata filter, or reranking stage.
- Similarity scores are omitted from the final knowledge data.
- Database retrieval may not preserve vector ranking unless the repository guarantees input-ID order.
- Semantic search does not merge or deduplicate chunks belonging to the same source.
- The EzyAI integration returns an empty list on failure, so callers cannot distinguish no results from a failed query based on the return value alone.
- The query embedding model must be compatible with the model used during indexing.
- The pipeline does not perform document- or chunk-level authorization.

# Summary

```text
Receive a question
→ select a vector service and collection
→ normalize the question
→ generate an embedding using the collection size
→ find the nearest vectors
→ extract chunk IDs
→ load content and metadata from the application database
→ build knowledge data
→ pass it to EzyAI
```

Separating the vector store from the content database keeps vector payloads small and business data easier to manage. Production integrations should add query validation, score-order preservation, access filtering, score thresholds, and safeguards ensuring that each collection uses the correct embedding model and vector backend.
