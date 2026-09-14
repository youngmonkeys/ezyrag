The EzyRAG data-write flow transforms source content into text chunks that can be searched by vector similarity. Each chunk is stored in the application database for full-content retrieval and upserted into a vector database for semantic search.

# Overall architecture

```mermaid
flowchart LR
    REQUEST["Write request"] --> COLLECTION["Select collection"]
    COLLECTION --> LOAD["Load source data"]
    LOAD --> CLEAN["Clean text"]
    CLEAN --> CHUNK["Split into chunks"]
    CHUNK --> HASH["Calculate content hash"]
    HASH --> SAVE["Insert or update chunk"]
    SAVE --> META["Save metadata"]
    META --> CHECK{"Content changed?"}
    CHECK -->|Yes| EMBED["Generate embedding"]
    CHECK -->|No| REUSE["Reuse embedding"]
    EMBED --> STORE["Store embedding"]
    STORE --> UPSERT["Upsert vector point"]
    REUSE --> UPSERT
    UPSERT --> CLEANUP["Remove surplus DB chunks"]
```

The pipeline consists of these component groups:

- The admin API accepts authenticated requests.
- A data loader converts each source type into a common input.
- Text cleaners normalize the content.
- A chunker splits the text into smaller passages.
- An embedding service converts each passage into a vector.
- The application database stores content, embeddings, and metadata.
- The vector database stores searchable vector points.

# Prerequisites

The system requires an active embedding service, vector database service, and chunking strategy. The target collection must exist, and its vector size must be compatible with the embedding model.

When a collection is created, EzyRAG first stores its configuration in the application database and then asks the vector database to create the corresponding collection when necessary. The actual vector size may be read back from the vector database and persisted in the internal configuration.

A write request may specify a vector database service and collection. When either value is absent, the system uses the configured default. Processing stops before ingestion if no matching collection can be found.

The administrative APIs for writing and deleting data require an authenticated caller and the RAG feature to be enabled.

# Accepting source data

A source is identified by:

- `sourceType`: the kind of source.
- `sourceId`: the source record identifier.

A source may also carry direct data and additional metadata. EzyRAG selects a data loader by `sourceType`; the request fails if no matching loader is registered.

The current design supports direct text, posts, products, and media. Integrating applications can register loaders for additional source types.

A loader may produce multiple inputs. A product can produce default and localized content, while a media item can produce one input from descriptive fields and additional inputs from extracted document content.

# Direct text

Direct text is handled differently from an existing source record. Before running the RAG pipeline, the system creates a knowledge-data record in the post store. The generated record becomes the actual source referenced by the chunks.

The source identifier in the original request is therefore not the final identifier attached to the chunks. Submitting direct text again currently creates a new source rather than updating the previously written text source.

# Loading and normalizing data

A data loader converts a source into one or more inputs. Each input contains content, a content type, and related metadata.

| Source | Indexed content | Attached metadata |
|---|---|---|
| Direct text | Text entered by an administrator | Request metadata |
| Post | Title and body | Title, slug, excerpt |
| Product | Name, codes, description, and localized content | Name, slug, product code, price, currency |
| Media | Descriptive fields and document content | Title, resource URL |

If the source record does not exist, the loader returns no inputs. The pipeline creates no new chunks and may subsequently remove old chunks for the same source from the application database.

The default cleaner normalizes Unicode to NFC, standardizes line endings, removes unnecessary control characters, compacts whitespace, and limits repeated blank lines. Multiple cleaners can be registered and are applied sequentially.

# Splitting data into chunks

After cleaning, text is sent to the configured chunker. The default strategy works in this order:

1. Strip HTML while preserving meaningful paragraph, heading, list, and line boundaries.
2. Keep the entire content as one chunk when it fits within the limit.
3. Split by paragraph and greedily pack consecutive paragraphs.
4. Split an oversized paragraph by sentence.
5. Hard-split by character count when a sentence is still too long.

Empty chunks are not created. Chunks retain source order and use one-based indexes. The current limit is measured in characters rather than embedding-model tokens.

# Detecting changes

For each chunk, EzyRAG calculates a SHA-256 hash from the cleaned, chunked content and stores it as `contentHash`.

An existing chunk is matched by this logical key:

```text
sourceType + sourceId + chunkIndex
```

The write rules are:

- If no chunk exists at the matching position, create one.
- If a chunk exists, retain its ID and update its content and hash.
- If the hash is unchanged and an embedding exists, reuse the embedding.
- If the hash changed or no embedding exists, generate a new vector.

Matching is positional rather than based on content similarity. Inserting text near the beginning of a document can shift later indexes and cause many chunks to be updated or re-embedded.

# Storing chunks and metadata

A chunk record contains its ID, source information, collection, index, full content, hash, embedding service name, embedding vector, and creation/update timestamps.

One chunk is written in this order:

1. Insert or update the content record.
2. Save metadata.
3. Generate an embedding when required.
4. Store the embedding and embedding service name.
5. Upsert the vector point into the vector database.

The application-database chunk ID is also used as the vector-point ID. Search results can therefore be mapped directly back to full content without a separate mapping table.

Chunk metadata is merged in this order:

```text
source metadata
→ loader input metadata
→ chunk-specific metadata
```

Later layers take precedence when keys collide. Full metadata is stored separately from the primary chunk record in the application database.

# Generating embeddings and writing vectors

When an embedding is required, the system sends the normalized chunk content and collection vector size to the embedding service. The returned vector and service name are stored on the chunk record.

Each chunk is then converted into a vector point:

```json
{
  "id": 456,
  "vector": [0.12, -0.08, 0.31],
  "payload": {
    "sourceType": "post",
    "sourceId": 123,
    "chunkIndex": 1
  }
}
```

Points are written with upsert semantics. A point with the same ID is replaced; otherwise, a new point is created. Full chunk metadata is not sent to the vector database by the default flow.

The pipeline currently upserts one chunk at a time even though the vector database abstraction accepts a list of points. Large documents may therefore generate many sequential requests.

# Re-ingesting a source

When reprocessing a source other than direct text, EzyRAG maps new chunks to existing chunks by `chunkIndex`. Existing records retain their IDs while content, hash, collection, metadata, and update time are refreshed. The vector point is upserted again with the same ID.

After processing completes, application-database chunks whose indexes exceed the new chunk count are deleted. For example, if the old source had five chunks and the new content has three, chunks four and five are removed from the application database.

# Deleting a chunk

When an administrator deletes an individual chunk, the system:

1. Loads the chunk and its collection.
2. Resolves the collection's vector database service.
3. Deletes the vector point from the vector database.
4. Deletes the chunk record from the application database.

Deleting the vector first preserves the information required to identify the point if the vector database call fails.

# Consistency and failure handling

The write flow crosses the application database, embedding provider, and vector database. There is no distributed transaction covering the entire pipeline, so a later failure can leave data written by an earlier step.

Possible intermediate states include:

- A chunk exists without an embedding.
- An embedding is stored, but its vector point was not upserted.
- Only some chunks from a source were updated.
- Metadata changed, but the vector point was not updated.
- A vector point was deleted while the internal record remains.

The pipeline does not roll back automatically. Re-running ingestion for the same source can repair most partial writes because chunks are updated and vector points are upserted again.

# Important limitations

- There is no shared transaction across the application database, embedding provider, and vector database.
- Surplus chunks removed after re-ingestion are currently deleted only from the application database; their vector points are not deleted during this cleanup step.
- Old metadata keys that are absent from a later ingestion depend on the metadata store's semantics; the pipeline does not clear all metadata before rewriting it.
- Embedding reuse is based only on the content hash and the presence of a vector. Changing the model, embedding service, or dimensions does not automatically trigger re-indexing.
- Changing the chunking strategy can shift many `chunkIndex` values.
- A collection's activation status is stored for administration, but the ingestion pipeline does not check it before writing.
- Processing is sequential, and vector upserts are not currently batched.
- Direct text creates a new source on every write and is not content-idempotent.
- The pipeline currently converts input to text; multimodal embedding is not implemented.
- The selected collection and active vector database service must point to the same backend.

# Summary

```text
Select collection
→ load data by source type
→ clean text
→ split into chunks
→ calculate hashes
→ insert or update chunks
→ save metadata
→ reuse or generate embeddings
→ store embeddings
→ upsert vector points
→ remove surplus DB chunks
```

Using the same ID for a chunk and its vector point makes it straightforward to retrieve source content from search results. `contentHash` avoids regenerating embeddings when content is unchanged. Because the pipeline writes across multiple systems, production deployments should add retry, reconciliation, and orphan-vector cleanup mechanisms.
