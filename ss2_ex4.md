Sơ đồ ASCII luồng dữ liệu ETL
┌──────────────────────────────────────────────────────────────┐
│                    RAW RESUME TEXT                           │
│                                                              │
│ "Nguyen Van A                                              │
│  Email: nguyenvana@gmail.com                                │
│  Phone: 0912345678                                          │
│  Java, Spring Boot, MySQL                                   │
│  3 years of experience..."                                   │
└───────────────────────────┬──────────────────────────────────┘
│
│ processResume(resumeText)
▼
┌──────────────────────────────────────────────────────────────┐
│                 CandidateETLService                          │
│                                                              │
│                        EXTRACT                               │
│               Nhận CV dạng String                            │
└───────────────────────────┬──────────────────────────────────┘
│
▼
┌──────────────────────────────────────────────────────────────┐
│                    TRANSFORM                                 │
│                                                              │
│  ┌─────────────────┐       ┌────────────────────────────┐   │
│  │   ChatModel     │──────►│       LLM / AI Model       │   │
│  └─────────────────┘       └─────────────┬──────────────┘   │
│                                           │                  │
│                                           │ JSON             │
│                                           ▼                  │
│                             ┌───────────────────────────┐    │
│                             │ BeanOutputConverter       │    │
│                             │                           │    │
│                             │ JSON → CandidateExtraction│    │
│                             └─────────────┬─────────────┘    │
└───────────────────────────────────────────┼──────────────────┘
│
▼
┌───────────────────────────┐
│   CandidateExtraction     │
│                           │
│ fullName                  │
│ phone                     │
│ email                     │
│ skills                    │
│ yearsExperience           │
└─────────────┬─────────────┘
│
│ Validation
▼
┌───────────────────────────┐
│     BUSINESS VALIDATION   │
│                           │
│ ✓ fullName != blank       │
│ ✓ email đúng Regex        │
│ ✓ yearsExperience >= 0    │
└─────────────┬─────────────┘
│
VALID    │
▼
┌───────────────────────────┐
│       LOAD                │
│                           │
│ Candidate Entity          │
└─────────────┬─────────────┘
│
│ @Transactional
▼
┌───────────────────────────┐
│ CandidateRepository       │
│                           │
│     JpaRepository         │
└─────────────┬─────────────┘
│
▼
┌───────────────────────────┐
│       SQL DATABASE        │
│                           │
│       candidates          │
└───────────────────────────┘

CandidateExtraction
│
▼
Validation
│
┌────┴────┐
│ INVALID │
└────┬────┘
│
▼
IllegalArgumentException
│
▼
Không lưu Database


Một điểm cần lưu ý về @Transactional

Code trên có ý tưởng:

processResume()
│
├── LLM call
│
├── Validation
│
└── saveCandidate()
│
└── @Transactional
│
└── Database

Tức là:

        LLM
         │
         │ Không giữ DB transaction
         ▼
    Validation
         │
         ▼
    @Transactional
         │
         ▼
       SQL

Đây là kiến trúc phù hợp hơn cho ETL này.

8. Trade-off: LLM Call bên trong @Transactional

Có hai phương án.

Phương án A — LLM nằm bên trong transaction

Ví dụ:

@Transactional
public Candidate processResume(String resumeText) {


    CandidateExtraction extraction =
            callLLM(resumeText);


    validate(extraction);


    Candidate candidate =
            convert(extraction);


    return candidateRepository.save(candidate);
}

Luồng:

BEGIN TRANSACTION
│
▼
Call LLM
│
│ 1s
│ 3s
│ 8s
│ 15s
▼
Validation
│
▼
INSERT DB
│
▼
COMMIT
Ưu điểm

1. Code đơn giản

Toàn bộ workflow nằm trong một method:

@Transactional
public Candidate processResume(...) {
...
}

Dễ đọc và dễ triển khai ban đầu.

2. Database rollback tự động

Nếu sau khi gọi LLM xảy ra lỗi DB:

LLM SUCCESS
↓
Validation SUCCESS
↓
INSERT FAIL
↓
ROLLBACK

Các thao tác DB đã thực hiện trong transaction sẽ được rollback.

3. Phù hợp nếu workflow có nhiều thao tác DB

Ví dụ:

Candidate
+
CandidateSkill
+
ResumeMetadata
+
AuditLog

cần commit đồng thời.

9. Nhược điểm lớn: Transaction quá dài

LLM là một external network call.

Ví dụ LLM mất:

10 seconds

thì transaction có thể tồn tại trong khoảng thời gian tương ứng.

Điều này đặc biệt nguy hiểm nếu trước khi gọi LLM đã có thao tác DB khiến connection được lấy từ pool.

Ví dụ:

@Transactional
public void process() {


    candidateRepository.findById(id);


    // Connection có thể đã được acquire
    // và transaction đang active.


    chatModel.call(prompt);


    candidateRepository.save(candidate);
}

Luồng:

Connection Pool
│
▼
Connection được acquire
│
▼
BEGIN TRANSACTION
│
▼
Database operation
│
▼
████████████████████████
LLM NETWORK CALL
████████████████████████
│
▼
Database operation
│
▼
COMMIT
│
▼
Connection trả về Pool

Nếu LLM mất 15 giây:

Connection có thể bị giữ trong ~15 giây

Trong hệ thống HR có hàng trăm CV:

100 CV
│
├── LLM request 1
├── LLM request 2
├── LLM request 3
├── ...
└── LLM request 100

thì transaction dài có thể làm giảm khả năng phục vụ của connection pool.

10. Connection Pooling — điểm cần hiểu chính xác

Có một nuance quan trọng:

@Transactional không đồng nghĩa với việc connection JDBC chắc chắn được lấy ngay tại thời điểm method bắt đầu.

JPA/Hibernate có thể lazy acquire connection.

Ví dụ:

@Transactional
public void process() {


    callLLM();


    candidateRepository.save(candidate);
}

Nếu chưa có thao tác DB trước callLLM(), connection thực tế có thể chỉ được acquire khi Hibernate cần thực hiện SQL.

Vì vậy không nên nói tuyệt đối:

"@Transactional luôn giữ connection từ đầu method."

Cách nói chính xác hơn là:

Transaction tồn tại trong suốt method; connection JDBC có thể được acquire khi persistence context thực hiện thao tác cần database. Nếu connection đã được acquire trước hoặc trong quá trình transaction, một external call dài có thể làm connection bị giữ lâu hơn cần thiết.

Đây là điểm rất quan trọng khi phân tích architecture.

11. Phương án B — LLM nằm ngoài transaction

Đây là phương án tôi khuyến nghị cho bài toán này.

public Candidate processResume(String resumeText) {


    CandidateExtraction extraction =
            callLLM(resumeText);


    validateCandidate(extraction);


    Candidate candidate =
            convertToEntity(extraction);


    return saveCandidate(candidate);
}


@Transactional
protected Candidate saveCandidate(Candidate candidate) {


    return candidateRepository.save(candidate);
}

Luồng:

                    ┌──────────────────┐
                    │    RAW RESUME     │
                    └────────┬─────────┘
                             │
                             ▼
                    ┌──────────────────┐
                    │     LLM CALL     │
                    │                  │
                    │  Network 5 sec   │
                    └────────┬─────────┘
                             │
                             ▼
                    ┌──────────────────┐
                    │    VALIDATION    │
                    └────────┬─────────┘
                             │
                             ▼
              ┌─────────────────────────────┐
              │      @Transactional         │
              │                             │
              │      INSERT Candidate       │
              │             │               │
              │           COMMIT             │
              └─────────────────────────────┘
                             │
                             ▼
                         DATABASE

Transaction chỉ bao quanh phần:

Database work

thay vì:

LLM network
+
validation
+
database
12. So sánh hai phương án
    Tiêu chí	LLM trong @Transactional	LLM ngoài @Transactional
    Code	Đơn giản	Tách thành nhiều bước
    Transaction duration	Dài	Ngắn
    Connection pool	Có nguy cơ giữ connection lâu	Tốt hơn
    LLM latency	Ảnh hưởng transaction	Không ảnh hưởng DB transaction
    DB rollback	Có	Có cho phần DB
    Network failure	Transaction rollback	Không có transaction cần rollback
    Scalability	Kém hơn khi LLM chậm	Tốt hơn
    Isolation DB	Transaction giữ lâu hơn	Transaction ngắn
    Phù hợp ETL	Không tối ưu	Khuyến nghị
13. Nhưng rollback có một giới hạn rất quan trọng

Giả sử:

BEGIN TRANSACTION
│
▼
Call LLM
│
▼
LLM trả kết quả thành công
│
▼
Database INSERT
│
X
DB ERROR
│
▼
ROLLBACK

Database có thể rollback:

INSERT
UPDATE
DELETE

nhưng không thể rollback API call tới LLM.

Ví dụ:

Your application
│
│ request
▼
LLM
│
▼
LLM processed request

Database rollback không thể nói:

"LLM hãy quay lại trạng thái trước khi tôi gọi API."

Đây là khác biệt giữa:

Local ACID transaction

và

Distributed operation.

14. Vì vậy LLM + DB không phải một ACID transaction duy nhất

Không nên suy nghĩ:

LLM + Database
↓
@Transactional
↓
Everything rollback được

Thực tế:

        ┌──────────────┐
        │     LLM      │
        │ External API │
        └──────┬───────┘
               │
               │ Không rollback bằng DB transaction
               │
               ▼
        ┌──────────────┐
        │ Application  │
        └──────┬───────┘
               │
               │
               ▼
        ┌──────────────┐
        │   Database   │
        │     ACID     │
        └──────────────┘

Nếu hệ thống lớn hơn, có thể dùng:

Outbox Pattern
Retry
Idempotency Key
Saga Pattern
Message Queue
Dead Letter Queue
trạng thái processing của CV

Ví dụ:

RECEIVED
↓
PROCESSING
↓
LLM_EXTRACTED
↓
VALIDATED
↓
PERSISTED

Nếu LLM lỗi:

PROCESSING
↓
LLM_FAILED
↓
RETRY

Điều này phù hợp hơn khi HR phải xử lý hàng nghìn CV/ngày.

15. Một vấn đề khác: duplicate email

Ngoài 3 validation yêu cầu, tôi khuyến nghị có thêm:

candidateRepository.existsByEmail(...)

và:

@Column(unique = true)
private String email;

Tại sao cần cả hai?

Application check:

existsByEmail()

giúp đưa ra message đẹp:

Candidate with this email already exists

Nhưng database unique constraint mới là lớp bảo vệ cuối cùng.

Ví dụ hai request đồng thời:

Request A ──► existsByEmail = false
Request B ──► existsByEmail = false


Request A ──► INSERT SUCCESS
Request B ──► INSERT FAIL

Nếu không có:

UNIQUE(email)

có thể xảy ra duplicate.

16. Prompt thực tế cho LLM

Ví dụ CV:

Nguyen Van An


Phone: 0912345678
Email: nguyenvanan@gmail.com


Backend Developer with 3 years of experience.


Skills:
- Java
- Spring Boot
- MySQL
- Docker
- Git

Prompt gửi tới LLM có thể có dạng:

You are an HR resume parser.


Extract candidate information from the resume.


Return ONLY valid JSON matching this structure:


{
"fullName": "string",
"phone": "string",
"email": "string",
"skills": ["string"],
"yearsExperience": 0
}


Resume:


Nguyen Van An


Phone: 0912345678
Email: nguyenvanan@gmail.com


Backend Developer with 3 years of experience.


Skills:
- Java
- Spring Boot
- MySQL
- Docker
- Git
17. Minh chứng prompt → JSON

Phần này cần phân biệt rõ: tôi không thể gọi trực tiếp Ollama/OpenAI instance của project bạn từ cuộc trò chuyện này, nên không nên ghi giả rằng đây là log chạy thực tế từ hệ thống của bạn.

Bạn có thể dùng đoạn dưới làm mẫu log minh chứng, sau đó thay bằng log thật khi chạy project:

================ RESUME ETL ================
- Spring Boot
- MySQL
- Docker
- Git




================ LLM PROMPT ================


You are an HR resume parser.


Extract candidate information from the resume.


Return ONLY valid JSON matching this structure:


{
"fullName": "string",
"phone": "string",
"email": "string",
"skills": ["string"],
"yearsExperience": 0
}


Resume:
Nguyen Van An


Phone: 0912345678
Email: nguyenvanan@gmail.com


Backend Developer with 3 years of experience.


Skills:
- Java
- Spring Boot
- MySQL
- Docker
- Git




================ LLM RESPONSE ================


{
"fullName": "Nguyen Van An",
"phone": "0912345678",
"email": "nguyenvanan@gmail.com",
"skills": [
"Java",
"Spring Boot",
"MySQL",
"Docker",
"Git"
],
"yearsExperience": 3
}




================ VALIDATION ================


[PASS] Full name is not blank
[PASS] Email format is valid
[PASS] Years of experience >= 0




================ DATABASE ================


Candidate entity created.


Full Name       : Nguyen Van An
Phone           : 0912345678
Email           : nguyenvanan@gmail.com
Skills          : Java, Spring Boot, MySQL, Docker, Git
Experience      : 3 years


[PASS] Candidate saved successfully.
==============================================
18. Có thể cải thiện Service thêm một bước

Trong production, nên tách Service thành:

CandidateETLService
│
├── LLM extraction
│
├── validation
│
└── CandidatePersistenceService
│
└── @Transactional

Ví dụ kiến trúc:

                 CandidateETLService
                         │
          ┌──────────────┼──────────────┐
          ▼              ▼              ▼
     Extract LLM     Validate       Transform
          │              │              │
          └──────────────┼──────────────┘
                         │
                         ▼
              CandidatePersistenceService
                         │
                    @Transactional
                         │
                         ▼
                  CandidateRepository
                         │
                         ▼
                     SQL DB

Lợi ích là transaction boundary rất rõ ràng.

19. Kết luận kiến trúc

Với Rikkei Academy HR Resume Parser, kiến trúc nên chọn là:

                    RAW CV
                      │
                      ▼
             ┌─────────────────┐
             │ CandidateETL     │
             │ Service          │
             └────────┬────────┘
                      │
                      ▼
                ┌───────────┐
                │ ChatModel │
                └─────┬─────┘
                      │
                      ▼
             ┌─────────────────┐
             │ BeanOutput      │
             │ Converter       │
             └────────┬────────┘
                      │
                      ▼
           CandidateExtraction
                      │
                      ▼
                 VALIDATION
             ┌────────┼────────┐
             │        │        │
             ▼        ▼        ▼
          fullName  email   experience
             │        │        │
             └────────┼────────┘
                      │
                    PASS
                      │
                      ▼
          @Transactional
          Persistence Layer
                      │
                      ▼
             CandidateRepository
                      │
                      ▼
                  SQL DB