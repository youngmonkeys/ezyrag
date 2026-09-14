Luồng ghi dữ liệu của EzyRAG chuyển nội dung nguồn thành các đoạn văn bản có thể tìm kiếm bằng vector. Mỗi đoạn được lưu ở cơ sở dữ liệu ứng dụng để truy xuất nội dung đầy đủ, đồng thời được upsert vào vector database để phục vụ tìm kiếm ngữ nghĩa.

# Kiến trúc tổng quát

```mermaid
flowchart LR
    REQUEST["Yêu cầu ghi dữ liệu"] --> COLLECTION["Chọn collection"]
    COLLECTION --> LOAD["Đọc dữ liệu nguồn"]
    LOAD --> CLEAN["Làm sạch văn bản"]
    CLEAN --> CHUNK["Chia thành các chunk"]
    CHUNK --> HASH["Tính content hash"]
    HASH --> SAVE["Lưu hoặc cập nhật chunk"]
    SAVE --> META["Lưu metadata"]
    META --> CHECK{"Nội dung thay đổi?"}
    CHECK -->|Có| EMBED["Sinh embedding"]
    CHECK -->|Không| REUSE["Tái sử dụng embedding"]
    EMBED --> STORE["Lưu embedding"]
    STORE --> UPSERT["Upsert vector point"]
    REUSE --> UPSERT
    UPSERT --> CLEANUP["Dọn chunk dư trong DB"]
```

Pipeline gồm các nhóm thành phần:

- API quản trị tiếp nhận yêu cầu đã xác thực.
- Data loader chuyển từng loại nguồn thành đầu vào thống nhất.
- Text cleaner chuẩn hóa văn bản.
- Chunker chia văn bản thành các đoạn nhỏ.
- Embedding service chuyển từng đoạn thành vector.
- Cơ sở dữ liệu ứng dụng lưu nội dung, embedding và metadata.
- Vector database lưu vector point để tìm kiếm tương đồng.

# Điều kiện trước khi ghi

Hệ thống cần có một embedding service, một vector database service và một chiến lược chia đoạn đang hoạt động. Collection đích phải tồn tại và kích thước vector của nó phải tương thích với embedding model.

Khi tạo collection, EzyRAG lưu cấu hình collection trong cơ sở dữ liệu ứng dụng rồi yêu cầu vector database tạo collection tương ứng nếu cần. Kích thước vector thực tế có thể được đọc lại từ vector database và cập nhật vào cấu hình nội bộ.

Yêu cầu ghi có thể chỉ định vector database service và collection. Khi các giá trị này để trống, hệ thống dùng cấu hình mặc định. Nếu không tìm thấy collection phù hợp, quá trình dừng trước khi xử lý dữ liệu.

API quản trị dùng để ghi hoặc xóa dữ liệu yêu cầu người gọi đã được xác thực và tính năng RAG đang được bật.

# Tiếp nhận dữ liệu nguồn

Một nguồn dữ liệu được nhận diện bởi:

- `sourceType`: loại nguồn dữ liệu.
- `sourceId`: định danh bản ghi trong nguồn đó.

Nguồn cũng có thể mang theo dữ liệu trực tiếp và metadata bổ sung. EzyRAG chọn data loader dựa trên `sourceType`; yêu cầu thất bại nếu không có loader tương ứng.

Các nhóm nguồn được hỗ trợ theo thiết kế hiện tại gồm văn bản trực tiếp, bài viết, sản phẩm và media. Ứng dụng tích hợp có thể đăng ký thêm loader cho loại nguồn khác.

Một loader có thể sinh nhiều đầu vào. Sản phẩm có thể tạo dữ liệu cho nội dung mặc định và các phiên bản ngôn ngữ; media có thể tạo một đầu vào từ các thuộc tính mô tả và nhiều đầu vào từ nội dung trích xuất trong tệp.

# Văn bản nhập trực tiếp

Văn bản nhập trực tiếp được xử lý khác với nguồn đã tồn tại. Trước khi chạy pipeline RAG, hệ thống tạo một bản ghi knowledge data trong kho bài viết. Bản ghi này trở thành nguồn thực tế mà các chunk tham chiếu tới.

Vì vậy, định danh nguồn trong yêu cầu ban đầu không phải định danh cuối cùng của các chunk. Mỗi lần gửi lại văn bản trực tiếp hiện tạo một nguồn mới, không cập nhật nguồn văn bản đã ghi trước đó.

# Đọc và chuẩn hóa dữ liệu

Data loader chuyển nguồn thành một hoặc nhiều đầu vào, mỗi đầu vào gồm nội dung, kiểu nội dung và metadata liên quan.

| Nguồn | Nội dung được lập chỉ mục | Metadata đi kèm |
|---|---|---|
| Văn bản trực tiếp | Nội dung do người quản trị nhập | Metadata của yêu cầu |
| Bài viết | Tiêu đề và nội dung | Tiêu đề, slug, tóm tắt |
| Sản phẩm | Tên, mã, mô tả và nội dung đa ngôn ngữ | Tên, slug, mã sản phẩm, giá, tiền tệ |
| Media | Thuộc tính mô tả và nội dung tài liệu | Tiêu đề, URL tài nguyên |

Nếu bản ghi nguồn không tồn tại, loader trả về tập dữ liệu rỗng. Pipeline không tạo chunk mới và sau đó có thể dọn các chunk cũ của cùng nguồn khỏi cơ sở dữ liệu ứng dụng.

Bộ làm sạch mặc định chuẩn hóa Unicode về NFC, thống nhất ký tự xuống dòng, loại bỏ ký tự điều khiển không cần thiết, thu gọn khoảng trắng và giới hạn số dòng trống liên tiếp. Kiến trúc cho phép đăng ký thêm nhiều cleaner; chúng được áp dụng tuần tự.

# Chia dữ liệu thành chunk

Sau khi làm sạch, văn bản được đưa vào chunker đang cấu hình. Chiến lược mặc định xử lý theo thứ tự:

1. Loại bỏ HTML nhưng giữ các ranh giới có ý nghĩa giữa đoạn văn, tiêu đề, danh sách và dòng.
2. Giữ toàn bộ nội dung thành một chunk nếu chưa vượt giới hạn.
3. Chia theo đoạn văn và ghép tuần tự trong giới hạn kích thước.
4. Chia đoạn quá dài theo câu.
5. Chia cứng theo số ký tự nếu một câu vẫn quá dài.

Chunk rỗng không được tạo. Các chunk giữ nguyên thứ tự xuất hiện trong nguồn và được đánh số từ `1`. Giới hạn hiện được tính theo số ký tự, không phải số token của embedding model.

# Phát hiện thay đổi

Với mỗi chunk, EzyRAG tính SHA-256 từ nội dung sau khi làm sạch và chia đoạn. Giá trị này được lưu dưới dạng `contentHash`.

Khóa logic dùng để đối chiếu một chunk cũ là:

```text
sourceType + sourceId + chunkIndex
```

Quy tắc ghi như sau:

- Chưa có chunk tại vị trí tương ứng: tạo bản ghi mới.
- Đã có chunk: giữ ID và cập nhật nội dung cùng hash.
- Hash không đổi và embedding cũ còn tồn tại: tái sử dụng embedding.
- Hash thay đổi hoặc chưa có embedding: gọi embedding service để sinh lại vector.

Việc đối chiếu dựa trên vị trí, không dựa trên mức độ giống nhau của nội dung. Khi một đoạn mới được chèn ở đầu tài liệu, chỉ số của nhiều chunk phía sau có thể thay đổi và khiến chúng phải được cập nhật hoặc tạo embedding lại.

# Lưu chunk và metadata

Bản ghi chunk chứa ID, thông tin nguồn, collection, vị trí, nội dung, hash, tên embedding service, vector embedding và thời gian tạo/cập nhật.

Thứ tự ghi một chunk là:

1. Thêm mới hoặc cập nhật bản ghi nội dung.
2. Lưu metadata.
3. Sinh embedding nếu cần.
4. Cập nhật embedding và tên embedding service.
5. Upsert vector point sang vector database.

ID của chunk trong cơ sở dữ liệu ứng dụng đồng thời được dùng làm ID của vector point. Nhờ đó, kết quả tìm kiếm có thể ánh xạ trực tiếp về nội dung đầy đủ.

Metadata của chunk được hợp nhất theo thứ tự:

```text
metadata nguồn
→ metadata của đầu vào do loader tạo
→ metadata riêng của chunk
```

Nếu có key trùng nhau, lớp phía sau được ưu tiên. Metadata đầy đủ được lưu trong cơ sở dữ liệu ứng dụng, tách khỏi bản ghi chunk chính.

# Sinh embedding và ghi vector

Khi cần tạo embedding, hệ thống gửi nội dung chunk đã chuẩn hóa tới embedding service cùng kích thước vector của collection. Kết quả được lưu vào bản ghi chunk cùng tên dịch vụ đã sử dụng.

Mỗi chunk sau đó được chuyển thành một vector point:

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

Vector point được ghi theo cơ chế upsert. Point cùng ID được thay thế; nếu chưa tồn tại thì được tạo mới. Metadata đầy đủ không được gửi sang vector database trong luồng mặc định.

Pipeline hiện upsert từng chunk riêng lẻ dù giao diện vector database hỗ trợ danh sách point. Tài liệu lớn vì vậy có thể phát sinh nhiều request tuần tự.

# Ghi lại một nguồn

Khi xử lý lại một nguồn không phải văn bản trực tiếp, EzyRAG ánh xạ chunk mới với chunk cũ theo `chunkIndex`. Bản ghi cũ giữ nguyên ID, trong khi nội dung, hash, collection, metadata và thời gian cập nhật được làm mới. Vector point được upsert lại bằng cùng ID.

Sau khi xử lý xong, các chunk trong cơ sở dữ liệu ứng dụng có chỉ số lớn hơn tổng số chunk mới sẽ bị xóa. Ví dụ, nếu nguồn cũ có năm chunk nhưng nội dung mới chỉ còn ba chunk, chunk số bốn và năm bị xóa khỏi cơ sở dữ liệu ứng dụng.

# Xóa một chunk

Khi người quản trị xóa một chunk cụ thể, hệ thống:

1. Đọc chunk và collection liên quan.
2. Xác định vector database service của collection.
3. Xóa vector point khỏi vector database.
4. Xóa bản ghi chunk khỏi cơ sở dữ liệu ứng dụng.

Việc xóa vector trước giúp hệ thống vẫn còn thông tin cần thiết để xác định point nếu lời gọi vector database thất bại.

# Nhất quán dữ liệu và xử lý lỗi

Luồng ghi đi qua cơ sở dữ liệu ứng dụng, embedding provider và vector database. Không có transaction phân tán bao trùm toàn bộ pipeline. Lỗi ở bước sau có thể để lại dữ liệu đã ghi ở bước trước.

Các trạng thái trung gian có thể gồm:

- Chunk tồn tại nhưng chưa có embedding.
- Embedding đã lưu nhưng vector point chưa được upsert.
- Chỉ một phần các chunk của nguồn đã được cập nhật.
- Metadata đã thay đổi nhưng vector point chưa cập nhật.
- Vector point đã bị xóa nhưng bản ghi nội bộ vẫn còn.

Pipeline không rollback tự động. Có thể chạy lại quá trình ingest cho cùng nguồn để khôi phục phần lớn trạng thái ghi dở dang vì các chunk được cập nhật và vector point được upsert lại.

# Giới hạn cần lưu ý

- Không có transaction chung giữa cơ sở dữ liệu ứng dụng, embedding provider và vector database.
- Chunk dư sau khi re-ingest hiện chỉ bị xóa khỏi cơ sở dữ liệu ứng dụng; vector point tương ứng không được xóa trong bước dọn này.
- Metadata cũ có key không còn xuất hiện phụ thuộc vào semantics của kho metadata; pipeline không xóa toàn bộ metadata trước khi ghi lại.
- Quyết định tái sử dụng embedding chỉ dựa trên hash nội dung và việc vector tồn tại. Đổi model, dịch vụ embedding hoặc số chiều không tự động buộc tái lập chỉ mục.
- Thay đổi chiến lược chia đoạn có thể làm thay đổi hàng loạt `chunkIndex`.
- Trạng thái kích hoạt của collection được lưu để quản trị nhưng pipeline không kiểm tra trạng thái này trước khi ghi.
- Pipeline xử lý tuần tự và chưa batch các lần upsert.
- Văn bản trực tiếp tạo nguồn mới trong mỗi lần ghi nên không idempotent theo nội dung.
- Pipeline hiện ép dữ liệu về văn bản; embedding đa phương thức chưa được triển khai.
- Collection được chọn và vector database service đang hoạt động phải trỏ tới cùng backend.

# Tóm tắt

```text
Chọn collection
→ tải dữ liệu theo loại nguồn
→ làm sạch
→ chia chunk
→ tính hash
→ thêm mới hoặc cập nhật chunk
→ lưu metadata
→ tái sử dụng hoặc sinh embedding
→ lưu embedding
→ upsert vector point
→ dọn chunk dư trong DB
```

Thiết kế dùng chung ID giữa chunk và vector point giúp truy xuất từ kết quả tìm kiếm về nội dung gốc đơn giản. `contentHash` giúp tránh tạo lại embedding khi nội dung không đổi. Do pipeline ghi qua nhiều hệ thống, triển khai vận hành nên có thêm cơ chế retry, đối soát và dọn vector mồ côi.
