# Thiết kế: Giao diện web cho người mua và người bán

- Ngày: 2026-12-08
- Trạng thái: chờ duyệt
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md), mục 6.8 "Giao diện demo"

## 1. Mục đích và lý do

Từ trước tới nay, muốn thử hệ thống thì phải gọi API bằng file `.http`, `curl` hoặc script. Mục tiêu của phần này là có một **giao diện web đơn giản** để đăng nhập bằng từng vai trò và tự tay đi hết các luồng nghiệp vụ.

Lý do làm ngay **trước giai đoạn 3**: các luồng nghiệp vụ của monolith đã ổn định, nên đây là lúc rẻ nhất để có công cụ kiểm thử bằng tay. Từ giai đoạn 3 trở đi, chính giao diện này dùng để quan sát hành vi của hệ thống khi bị tách service, chẳng hạn đơn ở trạng thái chờ hoặc service chậm.

Phần này thay đổi mục 6.8 của thiết kế tổng. Bản cũ ghi "trang demo tối giản ở cuối, quyết định sau". Bản này quyết định: **có làm, làm ngay bây giờ, và chỉ cho người mua và người bán**.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**
- Đăng nhập bằng **người mua** (`buyer1`…) để xem sản phẩm, thêm vào giỏ, sửa số lượng, checkout (thanh toán giả lập) và xem lịch sử, chi tiết đơn.
- Đăng nhập bằng **người bán** (`seller1`…) để tạo và đổi tên shop, quản lý sản phẩm (thêm, sửa, xoá), đặt tồn kho, xem đơn của shop và **xác nhận đã chuẩn bị hàng** cho đơn đã thanh toán.
- Chạy được bằng `docker compose up`, giống phần còn lại của dự án.
- Vẫn dùng được khi chuyển sang các giai đoạn sau, chỉ phải sửa cấu hình (xem mục 6).

**Phi mục tiêu**
- Giao diện admin, monitor hệ thống, nút chạy kịch bản tải. Phần này đã tách ra để làm sau, cùng giai đoạn 5–6.
- Tìm kiếm sản phẩm. Thiết kế tổng xếp đây vào phi mục tiêu, nên chỉ có danh sách phân trang và lọc theo shop.
- Ảnh sản phẩm, giao diện đẹp cho di động, đa ngôn ngữ.
- Đưa giao diện lên mạng công khai.

**Phản mục tiêu** (code chạy được nhưng vẫn coi là hỏng)
- Giao diện **tự chứa logic nghiệp vụ**: tự tính tiền, tự kiểm tra quyền sở hữu, hoặc chạm vào database. API là nguồn sự thật duy nhất; giao diện chỉ hiển thị và chuyển tiếp.
- Giao diện được đặt **bên trong monolith**, gắn chặt vào khối sắp bị tách ở giai đoạn 3.
- Phần giao diện tốn quá **~1,5 tuần** và lấn thời gian của lộ trình chính.

## 3. Ràng buộc

- Repo công khai: không commit secret.
- Chạy trên máy cá nhân (~15 GB RAM): app mới phải có `mem_limit` như các container khác.
- Không thêm toolchain Node hay bước build frontend. Mọi file tĩnh (CSS, JS) nằm sẵn trong repo.
- `ModularityTests` của monolith phải tiếp tục pass.

## 4. Các phương án đã cân nhắc

| Phương án | Mô tả | Đánh đổi |
|---|---|---|
| **A. Web app Spring riêng, Thymeleaf + HTMX** *(đã chọn)* | Maven module `web` là một app Spring Boot thứ hai. Đăng nhập Keycloak phía server, gọi API monolith và chuyển token đi kèm (BFF) | Chỉ dùng Java/Spring; token không nằm trong trình duyệt; thêm một mẫu kiến trúc cho portfolio. Đổi lại giao diện trông "cổ điển", không thể hiện kỹ năng frontend |
| B. SPA React + TypeScript | Ứng dụng riêng, đăng nhập PKCE trên trình duyệt, gọi API trực tiếp | Hiện đại, quen mắt nhà tuyển dụng. Đổi lại thêm hệ sinh thái Node, phải cấu hình CORS, token nằm trong trình duyệt, tốn thời gian hơn rõ rệt |
| C. Thymeleaf ngay trong monolith | Thêm controller trả HTML vào monolith | Nhanh nhất, nhưng phạm phản mục tiêu: gắn UI vào khối sắp tách và làm hỏng ranh giới module |

Người làm dự án chọn **A**. Lý do: trọng tâm portfolio là hệ phân tán chứ không phải frontend, nên ưu tiên ít công nghệ mới và ít thời gian.

## 5. Thiết kế

### 5.1 Kiến trúc

```
Trình duyệt ──(cookie phiên)──► web (8081) ──(Bearer token của người dùng)──► app/monolith (8080)
     │                              │
     └──── đăng nhập/đăng xuất ─────┴──► Keycloak (8180)
```

- Module Maven mới **`web`**, package `com.marketplace.web`, cùng parent POM với `monolith`. Đây là app riêng, chạy ở cổng 8081.
- Dùng `spring-boot-starter-oauth2-client` để đăng nhập bằng Authorization Code với Keycloak. Phiên đăng nhập giữ phía server; trình duyệt chỉ có cookie phiên.
- Mọi lời gọi tới API đi qua **một lớp client HTTP**. Lớp này gắn access token của người dùng hiện tại vào header (token relay) và tự làm mới token khi hết hạn. Địa chỉ API lấy từ biến cấu hình `MARKETPLACE_API_URL`.
- `web` **không có database** và không phụ thuộc vào code của `monolith`. Các DTO trong `web` là bản sao riêng, chỉ gồm các trường giao diện cần.
- Lỗi từ API (dạng ProblemDetail: 400, 403, 404, 409, 422) được hiện thành thông báo trên trang, không trả về trang lỗi trắng.

### 5.2 Đăng nhập và vai trò

- Thêm client Keycloak **`marketplace-web`** vào `keycloak/marketplace-realm.json`: bật standard flow, redirect URI `http://localhost:8081/*`. *(Quyết định của người viết)* Dùng **public client + PKCE** để không phải có client secret trong repo. Nếu Spring Security không hỗ trợ cấu hình này cho app phía server thì dùng confidential client, với secret dev lấy từ biến môi trường có giá trị mặc định, theo cùng cách `POSTGRES_PASSWORD` đang làm.
- Vai trò lấy từ `realm_access.roles` trong token, giống `KeycloakRealmRoleConverter` của monolith, rồi map thành `ROLE_BUYER` và `ROLE_SELLER`.
- Sau khi đăng nhập: người mua vào trang sản phẩm, người bán vào trang "Shop của tôi". Thanh điều hướng chỉ hiện mục của đúng vai trò. URL của vai trò khác trả 403.
- Đăng xuất là đăng xuất cả ở Keycloak (RP-initiated logout), để chuyển sang tài khoản khác mà không phải xoá cookie.
- Phân quyền ở `web` chỉ để điều hướng cho đúng. **Monolith vẫn là nơi kiểm tra quyền thật.**

### 5.3 Màn hình

**Người mua**

| Màn hình | API dùng |
|---|---|
| Danh sách sản phẩm (phân trang, lọc theo shop), mỗi sản phẩm có nút "Thêm vào giỏ" | `GET /api/products`, `GET /api/shops`, `PUT /api/cart/items/{id}` |
| Chi tiết sản phẩm | `GET /api/products/{id}` |
| Giỏ hàng: sửa số lượng, xoá dòng, báo sản phẩm không còn bán, nút "Thanh toán" | `GET /api/cart`, `PUT`/`DELETE /api/cart/items/{id}`, `POST /api/checkout` |
| Kết quả checkout: trạng thái **từng đơn theo shop**, có lý do huỷ nếu bị huỷ | phản hồi của `POST /api/checkout` |
| Lịch sử đơn và chi tiết đơn | `GET /api/orders`, `GET /api/orders/{id}` |

**Người bán**

| Màn hình | API dùng |
|---|---|
| Shop của tôi: danh sách, tạo shop, đổi tên, xoá (slug không đổi được, theo API hiện có) | `GET /api/seller/shops` *(mới, mục 5.4)*, `POST`/`PUT`/`DELETE /api/shops` |
| Sản phẩm của một shop: thêm, sửa, xoá, đặt tồn kho ngay trên dòng | `GET /api/products?shopId=`, `POST`/`PUT`/`DELETE /api/products`, `GET`/`PUT /api/inventory/{productId}` |
| Đơn của shop, nút **"Đã chuẩn bị hàng"** cho đơn `PAID` | `GET /api/seller/shops/{shopId}/orders`, `POST /api/orders/{id}/confirm` |

- Các thao tác nhỏ (thêm vào giỏ, đổi số lượng, đặt tồn kho, xác nhận đơn) dùng **HTMX** để chỉ cập nhật phần trang liên quan. Thao tác lớn (tạo shop, tạo sản phẩm) dùng form thường và chuyển trang.
- Tồn kho trên trang sản phẩm của shop được lấy bằng một lời gọi `GET /api/inventory/{productId}` cho mỗi sản phẩm trên trang (tối đa 20). Cách này chấp nhận được cho demo, nên chưa cần API lấy hàng loạt.
- Trang đơn hiện được mọi trạng thái trong `OrderStatus`. Đơn ở trạng thái chưa kết thúc (`PENDING`, `RESERVED`) sẽ tự tải lại vài giây một lần bằng HTMX polling. Hiện tại trạng thái này không xuất hiện, nhưng từ giai đoạn 4 checkout bất đồng bộ thì sẽ có.

### 5.4 Thay đổi ở monolith

Chỉ có một thay đổi:
- **`GET /api/seller/shops`**: trả về các shop do người bán hiện tại sở hữu. Chỉ vai trò `seller` được gọi, có phân trang giống `GET /api/shops`, và có test tích hợp. Lý do: hiện `GET /api/shops` trả về shop của mọi người. Lọc phía giao diện theo `ownerId` thì sai khi có nhiều trang, và vi phạm phản mục tiêu "giao diện tự chứa logic".

### 5.5 Giao diện và file tĩnh

- Template Thymeleaf, một layout chung có thanh điều hướng, tên người dùng và nút đăng xuất.
- *(Quyết định của người viết)* CSS dùng **Pico.css** (kiểu classless, đẹp vừa đủ mà không phải tự viết CSS). HTMX được lưu thành file tĩnh trong `web/src/main/resources/static/`, không tải từ CDN, để chạy được khi không có mạng.
- *(Quyết định của người viết)* Chữ trên giao diện viết **tiếng Việt**, cùng ngôn ngữ với README. Code và tên biến viết tiếng Anh như phần còn lại của repo.

### 5.6 Chạy và dữ liệu demo

- Thêm service **`web`** vào `compose.yaml`: phụ thuộc `app` và `keycloak`, cổng `8081:8081`, `mem_limit` khoảng 384m, `MARKETPLACE_API_URL=http://app:8080`.
- **Lưu ý về Keycloak:** token mang issuer `http://localhost:8180` (do `KC_HOSTNAME`). Trình duyệt được chuyển tới `localhost:8180`, nhưng container `web` phải gọi token endpoint qua `http://keycloak:8080`. Vì vậy cấu hình provider của `web` khai báo **từng endpoint riêng** (authorization URI cho trình duyệt; token, JWKS và user-info cho mạng Compose) thay vì tự dò bằng `issuer-uri`. Đây là chỗ dễ vướng nhất; nên làm và kiểm tra nó đầu tiên.
- *(Quyết định của người viết)* Thêm **`scripts/seed-demo.sh`**: gọi API để tạo sẵn shop và sản phẩm cho `seller1`, `seller2`, kèm tồn kho. Nhờ vậy người mua có hàng để mua ngay sau `docker compose up`. Script viết bằng `curl` và `jq` như `smoke.sh`.
- Cập nhật README: mục "Chạy nhanh" thêm `http://localhost:8081`, danh sách tài khoản demo và mật khẩu dev.

### 5.7 Kiểm thử

- **Test của `web`** dùng MockMvc với lớp client API được giả lập (không cần Keycloak hay monolith thật). Các test cần có:
  - Mỗi vai trò chỉ vào được màn hình của mình; người chưa đăng nhập bị chuyển sang trang đăng nhập.
  - Mỗi màn hình hiển thị đúng dữ liệu API trả về.
  - Lỗi API (409, 422, 403) hiện thành thông báo trên trang.
  - Lời gọi API có gắn token của người dùng hiện tại.
- **Test của monolith** cho `GET /api/seller/shops`: chỉ trả shop của chủ, và người mua bị 403.
- **Kiểm tra end-to-end bằng tay** theo một checklist ngắn trong README hoặc kế hoạch: người bán tạo shop, sản phẩm và tồn kho; người mua mua hàng; người bán xác nhận đơn.
- CI: module `web` chạy trong `./mvnw verify` hiện có. Có thể mở rộng `scripts/smoke.sh` để kiểm tra `web` đã lên (health check).

### 5.8 Ảnh hưởng tới các giai đoạn sau

- **Giai đoạn 3:** `MARKETPLACE_API_URL` trỏ sang Gateway thay vì monolith. Gateway phải chuyển header `Authorization`.
- **Giai đoạn 4:** checkout trả về đơn `PENDING`. Trang kết quả và trang đơn đã có polling nên không cần sửa, chỉ cần kiểm tra lại.
- **Giai đoạn 8:** thêm `web` vào Helm chart.

## 6. Để lại cho người triển khai

- Cách tổ chức controller, template và lớp client API trong `web`. Có thể dùng Spring HTTP interface (`@HttpExchange`) hoặc `RestClient`, tuỳ người làm.
- Cách gắn token vào lời gọi API (interceptor của Spring Security cho `RestClient` hoặc tự viết), miễn là token được làm mới khi hết hạn.
- Dockerfile cho `web`: dùng chung Dockerfile hiện có với tham số module, hoặc viết Dockerfile riêng.
- Phiên bản cụ thể của HTMX và Pico.css.
- Cập nhật mục 6.8 và bảng tiến độ ở mục 9 của thiết kế tổng sau khi xong.
