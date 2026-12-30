# DB 데이터 이관 엔진 (Oracle → PostgreSQL)
[![Java](https://img.shields.io/badge/Java_21-ED8B00?style=flat&logo=openjdk&logoColor=white)]()
[![Spring Boot](https://img.shields.io/badge/Spring_Boot_3.2-6DB33F?style=flat&logo=springboot&logoColor=white)]()
[![Spring Batch](https://img.shields.io/badge/Spring_Batch-6DB33F?style=flat&logo=spring&logoColor=white)]()
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?style=flat&logo=postgresql&logoColor=white)]()
[![Oracle](https://img.shields.io/badge/Oracle-F80000?style=flat&logo=oracle&logoColor=white)]()
[![HikariCP](https://img.shields.io/badge/HikariCP-000000?style=flat&logo=java&logoColor=white)]()
[![JDBC](https://img.shields.io/badge/Spring_JDBC-6DB33F?style=flat&logo=spring&logoColor=white)]()
## 개요

- Java 21, Spring Boot, Spring Batch 기반
- Oracle → PostgreSQL로 140여 개 테이블 이관

테이블마다 DTO와 이관 코드를 작성하지 않고, JDBC 메타데이터로 이관 대상을 찾아 테이블별 Spring Batch 작업을 구성합니다.
대상 PostgreSQL에는 원본 컬럼과 호환되는 테이블이 미리 생성되어 있어야 합니다.

## 대용량 이관 검증 | 140개 테이블 · 1,400만 행

**1,400만 행을 170.575초에 이관하고 모든 행의 값을 검증했습니다.** 초당 약 82,075행을 처리했습니다.

| 항목 | 측정 조건 |
| --- | --- |
| 환경 | 로컬 파일 기반 H2(Oracle 호환 모드) → PostgreSQL 17.2 |
| 데이터 | 합성 데이터 140개 테이블 × 10만 행 |
| 처리 방식 | 최대 5개 테이블 동시 실행 · Chunk당 1,000행 · 총 14,000개 데이터 Chunk |
| 측정 범위 | 테이블 탐색부터 Job 종료까지, 예열 없이 1회(원본 생성·사후 검증 제외) |
| 검증 | 테이블별 행 수와 전체 행의 ID 범위·소수·문자열·NULL·시각을 생성 규칙과 대조 |

이 수치는 운영 Oracle 서버에서 측정한 결과가 아닙니다. 테스트 규모는 운영 Job의 처리 한도가 아닙니다.
[실측 로그와 재현 방법](BENCHMARK.md)

## 동시 실행 수 비교 | 140개 테이블 · 14만 행

**동시에 처리하는 테이블 수를 1개에서 5개로 늘렸을 때 이관 시간 중앙값이 5.82초에서 2.62초로 약 55% 단축됐습니다.**
같은 Job에서 동시 실행 수만 바꾼 결과입니다. **55% 단축은 14만 행 비교에만 해당하며, 1,400만 행 시험에서는 단축률을 측정하지 않았습니다.**

| 동시 실행 테이블 | 이관 시간 중앙값 | 최솟값 ~ 최댓값 |
| ---: | ---: | ---: |
| 1개 (순차) | 5.820초 | 4.217 ~ 11.026초 |
| 3개 | 3.347초 | 1.528 ~ 4.662초 |
| 5개 (기본값) | **2.623초** | 1.410 ~ 3.686초 |

- **환경:** 로컬 H2(Oracle 호환 모드) → PostgreSQL 17.2, 합성 데이터 140개 테이블 × 1,000행
- **측정:** 예열 1회 후 조건별 3회씩 순서를 바꿔 실행. 테이블 탐색부터 Job 종료까지 측정하고 데이터 생성·초기화·결과 검증은 제외
- **정합성:** 측정 9회 모두 테이블별 행 수와 각 행의 기본 키 범위·소수·문자열·NULL·시각이 생성 규칙과 일치

실제 Oracle 운영 환경에서 측정한 값은 아닙니다. 테이블당 한 Chunk만 처리했고 실행별 편차가 있어,
대형 단일 테이블의 처리량이나 다른 환경의 최적 동시 실행 수를 이 결과로 판단할 수 없습니다.

## 이번 개선 내용

| 항목 | 변경 내용 |
| --- | --- |
| 동시 실행 제어 | 코드에 고정한 5개 제한을 `migration.concurrency` 설정으로 분리. 기본값 5, 1 미만은 시작 시 거부 |
| 통합 테스트 | 운영 연결 설정 없이 실제 이관 Job을 호출하는 `migrationCheck` 추가 |
| 데이터 검증 | 누락·중복뿐 아니라 값 변환 오류도 확인하도록 전체 행을 생성 규칙과 대조 |

### 검증 실행

JDK 21에서 다음 명령을 실행합니다. `MIG_TEST_DB`가 없으면 H2 간 이관으로 테이블 2개에 각각 1,001행을 넣어
1,000행 Chunk 이후 마지막 1행까지 저장되는지 확인합니다. 이 기본 검사는 위 성능 측정과 별개입니다.

```powershell
.\gradlew.bat migrationCheck
```

PostgreSQL 측정에는 매번 **빈 테스트 전용 DB**가 필요합니다. 기존 14만 행 비교는 `MIG_PROFILE=small`로 실행합니다.
[환경 설정과 회차별 측정값](BENCHMARK.md) · [검증 코드](src/test/java/com/kdm/migration/MigrationCheck.java)

## 이관 흐름

1. `DatabaseMetaData`로 KDM 스키마의 테이블을 조회하고 `BIN$`으로 시작하는 이름을 제외합니다.
2. 테이블마다 Step과 Flow를 만들고 Spring Batch Split으로 동시에 실행할 Flow 수를 제한합니다.
3. `JdbcCursorItemReader`로 읽은 행을 Map으로 변환하고, 1,000행 단위로 JDBC `batchUpdate`를 실행합니다.

현재 Writer는 단순 INSERT를 사용합니다. **재실행 시 중복을 자동으로 제거하지 않습니다.**
아래 트러블슈팅의 재적재 절차는 운영 당시의 대응 방식이며 Job이 대상 테이블을 자동으로 비우지는 않습니다.

---

## 1. DTO를 만들지 않기로 한 이유

처음에는 테이블마다 DTO + Mapper를 만드는 구조를 생각했는데  
140개 테이블 기준으로 보면 구조가 너무 무거워짐

- DTO 클래스 140개 이상
- 스키마 변경 시 전부 수정 필요

이걸 굳이 컴파일 타임에 고정해야 할지 의문이 들었고,  
`ColumnMapRowMapper` 기반으로 Map 구조를 사용하는 방식으로 변경

### 느낀 점

- 개발 속도는 확실히 빨라짐
- 원본과 대상의 컬럼명·타입이 호환되면 DTO나 Mapper 수정 없이 이관 가능

다만

- 타입 안정성이 사라지고
- 디버깅 시 명확성이 떨어지는 단점 존재

결론적으로 이관 작업처럼 "한 번에 흘려보내는 데이터"에는 적합한 선택이라고 판단

---

## 2. 테이블 목록 자동화에 대한 고민

초기에는 YAML로 이관 대상 테이블을 관리하려 했지만  
운영 관점에서 다음과 같은 문제가 있다고 판단

- 테이블 추가 시 누락 가능
- 수동 관리에 따른 휴먼 에러

그래서 `DatabaseMetaData`를 활용하여  
특정 스키마(KDM)의 테이블을 자동으로 조회하는 방식으로 변경

### 느낀 점

- 전체 이관 작업에는 매우 적합
- 설정 관리 부담이 사라짐

하지만

- 특정 테이블 제외
- 실행 순서 제어

같은 요구사항에는 추가 로직이 필요

결국 자동화와 제어성 사이의 트레이드오프가 존재

---

## 3. 병렬 처리에 대한 접근

140개 테이블을 순차 처리할 경우 수행 시간이 과도하게 증가

Spring Batch의 Flow + Split 구조를 활용해 병렬 처리 적용

### 고민했던 부분

- 스레드 수를 늘리면 선형적으로 빨라지는지
- DB가 이를 감당할 수 있는지

### 운영 당시 관찰

- CPU보다 DB Connection Pool이 병목이 되는 경우가 많았음
- 스레드 수를 늘리는 것만으로는 성능 개선에 한계 존재

병렬 처리는 스레드 수 조절 문제가 아니라  
DB 자원과 함께 튜닝해야 하는 문제라는 점을 체감

---

## 트러블슈팅 기록

### 1. Reader 직접 생성 시 발생한 문제

루프 내부에서 Reader를 직접 생성했을 때  
JdbcTemplate이 초기화되지 않아 NullPointerException 발생

Spring Batch가 Bean lifecycle에 의존하고 있다는 점을 인지하지 못했던 것이 원인

`afterPropertiesSet()`을 수동 호출하여 초기화를 강제 수행

### 느낀 점

프레임워크가 내부적으로 수행해주는 초기화 과정에 대한 이해가 부족했음을 인지

---

### 2. ON CONFLICT 사용 실패

PostgreSQL에서 ON CONFLICT 구문 사용 중 오류 발생

원인은 일부 테이블에 Unique Index가 존재하지 않았기 때문

구조를 다음과 같이 변경

- Paging 방식 → Cursor 방식
- Upsert → 단순 Insert

### 느낀 점

이관 작업에서는 항상 Upsert가 필요한 것은 아니었고  
불필요한 복잡도를 추가하고 있었다고 판단

이후 실패 시 재적재하는 방식으로 전략 변경

---

### 3. Connection Reset 문제

대량 데이터 이관 중 커넥션이 끊기는 현상 발생

DB 문제가 아닌 네트워크 인프라(방화벽, 프록시) 영향으로 판단

HikariCP keepalive 설정을 적용하여 해결

### 느낀 점

데이터 이관은 애플리케이션 영역뿐 아니라  
인프라 환경의 영향을 크게 받는 작업

---

### 4. 재시작 전략에 대한 고민

Cursor 방식 도입 이후 발생한 문제

- 실패 시 처리 지점 추적 어려움
- 재시작 시 중복 데이터 발생 가능

복잡한 추적 로직 대신 운영 단순성을 선택

- 실패 시 대상 테이블 TRUNCATE
- 전체 재적재 방식 적용

### 느낀 점

완벽한 재시작 메커니즘보다  
운영자가 이해하기 쉬운 방식이 더 중요할 수 있음

---

## 정리

이 작업은 기술 선택의 문제가 아니라  
복잡도를 어디까지 허용할 것인지 결정하는 과정에 가까웠음

- DTO vs Map
- 자동화 vs 제어
- Paging vs Cursor
- 정합성 보장 vs 운영 단순화

각 선택에는 명확한 트레이드오프가 존재

---

## 개인적으로 얻은 것

- Spring Batch 동작 방식에 대한 이해
- JDBC 기반 처리에서의 성능 포인트 체감
- 병렬 처리와 DB 자원의 관계 이해
- 운영 가능한 시스템 설계의 중요성 인식

---

## 최근 정리한 부분

이관 코드에서 동적 SQL을 만드는 부분을 분리하고, 최소한의 안전성 검증을 추가했습니다.

- `MigrationSqlBuilder`를 추가해 INSERT SQL 생성 책임을 분리했습니다.
- `MigrationSqlBuilderTest`를 추가해 정상 SQL 생성, 위험한 테이블명 거부, 빈 컬럼 목록 거부를 검증했습니다.
- 앞으로 더 확인하고 싶은 이관 기준은 [이관 검증 노트](docs/verification.md)에 정리했습니다.
