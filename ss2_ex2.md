1. Nguyên nhân lỗi cốt lõi

Đoạn code:

@GetMapping("/api/v1/ai/stream")
public Flux<String> getStreamResponse(@RequestParam String message) {
return chatModel.stream(new Prompt(message))
.map(response -> response.getResult().getOutput().getText());
}

chưa khai báo endpoint trả về text/event-stream.

Khi trả về Flux<String> nhưng không chỉ rõ media type, Spring có thể xử lý response như một HTTP response thông thường, đặc biệt nếu phía client đang chờ application/json. Khi đó client có thể không render từng phần tử ngay mà chờ response hoàn tất.

Đối với SSE, nên khai báo rõ:

produces = MediaType.TEXT_EVENT_STREAM_VALUE

Ngoài ra còn 2 điều kiện quan trọng:

Ứng dụng phải chạy trên Spring WebFlux, không phải chỉ Spring MVC.
chatModel.stream(...) phải thực sự tạo ra các chunk trong quá trình LLM sinh câu trả lời. Nếu upstream vẫn blocking và chỉ trả về kết quả cuối cùng thì Controller cũng không thể tự biến nó thành stream thật.
2. SSE hoạt động như thế nào?

SSE — Server-Sent Events — là cơ chế để server giữ HTTP connection mở và gửi nhiều event về client theo thời gian.

Luồng hoạt động:

Client
|
| GET /api/v1/ai/stream?message=...
|
v
Spring WebFlux Controller
|
| Flux<ChatResponse>
|
v
chatModel.stream()
|
| chunk 1
| chunk 2
| chunk 3
| chunk 4
| ...
v
HTTP Response
Content-Type: text/event-stream
|
+----> data: chunk 1
|
+----> data: chunk 2
|
+----> data: chunk 3
|
+----> data: chunk 4

Thay vì:

Client request
↓
LLM xử lý 20 giây
↓
Trả toàn bộ kết quả

SSE cho phép:

Client request
↓
LLM
↓
chunk 1 ──→ Client
↓
chunk 2 ──→ Client
↓
chunk 3 ──→ Client
↓
chunk 4 ──→ Client
↓
...

Ví dụ dữ liệu SSE trên HTTP có thể có dạng:

data: Xin


data: chào


data: bạn


data: , tôi


data: có thể


data: hỗ trợ...

Mỗi event được phân tách bằng dòng trống.

3. Vai trò của Flux

Flux<T> là Publisher trong Reactive Streams, có thể phát ra 0 đến N phần tử.

Ví dụ:

Flux<String>

có thể phát:

"Xin"
"chào"
"bạn"

theo thời gian.

Trong code:

chatModel.stream(new Prompt(message))

nếu chatModel.stream() thực sự streaming, nó có thể tạo:

ChatResponse 1
ChatResponse 2
ChatResponse 3
ChatResponse 4
...

Sau đó:

.map(response -> response.getResult().getOutput().getText())

chuyển mỗi ChatResponse thành phần text tương ứng.

Vì vậy về mặt Reactive Pipeline:

Flux<ChatResponse>
↓
map()
↓
Flux<String>

là hoàn toàn hợp lý.

4. Tại sao Flux<String> vẫn có thể bị client chờ?

Đây là điểm rất dễ nhầm.

Flux không đồng nghĩa với SSE.

Có sự khác nhau giữa:

Flux<String>

và:

Content-Type: text/event-stream

Flux chỉ mô tả dòng dữ liệu reactive.

SSE là cách HTTP serialize và truyền dòng dữ liệu đó tới client.

Nếu endpoint trả:

Flux<String>

nhưng response được xử lý như JSON:

Content-Type: application/json

thì dữ liệu có thể được biểu diễn theo kiểu:

[
"Xin",
"chào",
"bạn",
"..."
]

Client thường sẽ quan tâm đến toàn bộ JSON document, nên có thể không hiển thị từng chunk như SSE.

Trong khi đó:

Content-Type: text/event-stream

cho client biết:

Đây là một stream event. Hãy xử lý từng event ngay khi nhận được.

5. Controller nên sửa như thế nào?

Một phiên bản đơn giản:

package com.rlogistics.controller;


import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;


@RestController
public class AiController {


    private final ChatModel chatModel;


    public AiController(ChatModel chatModel) {
        this.chatModel = chatModel;
    }


    @GetMapping(
            value = "/api/v1/ai/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public Flux<String> getStreamResponse(
            @RequestParam String message
    ) {
        return chatModel.stream(new Prompt(message))
                .map(response ->
                        response.getResult()
                                .getOutput()
                                .getText()
                )
                .filter(text -> text != null && !text.isEmpty());
    }
}

Điểm sửa quan trọng nhất:

produces = MediaType.TEXT_EVENT_STREAM_VALUE

và:

.filter(text -> text != null && !text.isEmpty())

để tránh gửi các chunk rỗng/null.

6. Phiên bản SSE rõ ràng hơn

Nếu muốn thể hiện rõ rằng Controller đang trả về SSE event, có thể sử dụng ServerSentEvent.

package com.rlogistics.controller;


import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;


@RestController
public class AiController {


    private final ChatModel chatModel;


    public AiController(ChatModel chatModel) {
        this.chatModel = chatModel;
    }


    @GetMapping(
            value = "/api/v1/ai/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public Flux<ServerSentEvent<String>> getStreamResponse(
            @RequestParam String message
    ) {


        return chatModel.stream(new Prompt(message))
                .map(response ->
                        response.getResult()
                                .getOutput()
                                .getText()
                )
                .filter(text -> text != null && !text.isBlank())
                .map(text ->
                        ServerSentEvent.<String>builder()
                                .data(text)
                                .build()
                );
    }
}

Đây là cách rõ ràng và phù hợp hơn khi bài yêu cầu SSE.

Spring sẽ serialize mỗi:

ServerSentEvent<String>

thành dữ liệu SSE tương ứng.

Ví dụ client có thể nhận:

data: Xin


data: chào


data: bạn


data: , tôi có thể hỗ trợ bạn về thủ tục thôn