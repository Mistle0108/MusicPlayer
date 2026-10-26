# Android 연결·음악 동기화 프로토콜 v1

2026-10-22 기준. 기기 연결, 음악 목록·플리·즐겨찾기·셔플/반복 설정 전송, 실제 음원 다운로드와 폰의 로컬 재생을 제공한다.

## 서버 실행

PC 설정의 ‘안드로이드 연동’에서 사설 네트워크 주소를 선택하고 서버를 켠다. Windows 네트워크 프로필이 Private 또는 DomainAuthenticated인 RFC1918 IPv4 주소만 선택할 수 있다. 선택한 주소의 TCP 40443에 바인딩한다. 공용 네트워크·전체 인터페이스 바인딩·포트포워딩은 사용하지 않는다.

기본값은 꺼짐이다. 사용자가 켜면 주소와 사용 여부를 기존 라이브러리 설정에 저장하고 다음 PC 앱 실행에서 같은 사설 주소를 사용할 수 있을 때 재시작한다. 실패하면 자동으로 다른 인터페이스에 열지 않고 설정에 오류를 표시한다. 네트워크 프로필 확인은 시작할 때 수행하며, 실행 도중 프로필 변경을 상시 감시하는 기능은 아직 없다.

서버는 Electron main 프로세스의 모듈이다. 별도 설치 서비스가 아니며 앱 종료 시 함께 종료된다. 트레이로 숨긴 상태에서는 유지된다. 서버 끄기는 음악 재생을 중지하지 않는다.

## HTTPS와 저장

- PC에서 EC P-256, SHA-256 자체 서명 인증서를 비동기로 생성한다. 인증서 SAN에 선택한 IP를 포함하며 TLS 1.2 이상을 사용한다.
- 인증서·개인키·서버 ID·등록 기기는 PC 사용자 데이터 폴더의 `android-sync/identity.json`에 Electron safeStorage로 암호화하여 저장한다. 토큰 원문 대신 SHA-256 검증값을 저장한다.
- 주소가 인증서 SAN과 맞지 않거나 인증서 갱신이 필요하면 새 신원을 생성한다. 이 경우 폰은 새 QR로 다시 연결해야 한다. 기존 신원을 해독하지 못하면 임의로 초기화하지 않고 오류를 표시한다.
- 폰은 QR의 인증서 원문과 SHA-256 지문 일치를 확인하고 해당 인증서만 별도 KeyStore의 신뢰 앵커로 사용한다. Android 기본 TrustManager와 HTTPS의 IP/SAN 검증을 유지한다. 모든 인증서를 신뢰하거나 HostnameVerifier를 해제하지 않는다.
- 폰의 주소·인증서·토큰은 Android Keystore의 AES-GCM 키로 암호화한 뒤 앱 내부 SharedPreferences에 저장한다. 백업과 기기 이전은 제외한다.
- API는 리다이렉트와 브라우저 Origin 요청을 허용하지 않는다. Host는 실제 서버 주소·포트와 일치해야 한다. URL에 인증 토큰을 넣지 않는다.

## 최초 연결

1. PC에서 ‘연결 QR 만들기’를 누른다. QR은 별도 창에 전체가 보이도록 표시하고 정수 픽셀 격자로 생성한다. 새 초대 비밀값은 2분 동안 유효하다.
2. QR 또는 수동 붙여넣기로 폰에 아래 JSON을 전달한다. QR의 주소는 사설 IPv4 HTTPS만 허용하며 임의 DNS·외부 주소·경로·쿼리는 거부한다.
3. 폰이 인증서를 검증한 연결에서 초대 비밀값과 기기 이름을 보낸다. PC는 초대를 한 번 소모하고 승인 대기 요청을 만든다.
4. PC에서 기기 이름을 보고 승인하거나 거절한다. 기기 이름은 식별 편의용이며, QR의 비밀값과 PC 승인이 인증 기준이다.
5. 폰은 별도의 일회용 pollSecret으로 승인 상태를 조회한다. 승인 응답으로 받은 기기별 토큰을 암호화 저장한다. 승인 결과는 한 번만 전달한다.

수동 연결은 PC 주소 입력이 아니라 ‘수동 연결 정보 복사’로 복사한 전체 JSON을 전달하는 방식이다. 폰에서는 이 입력을 권한 요청·통신 전에 검증하며 주소만 입력하거나 필드가 누락되면 구체적으로 다시 복사할 방법을 안내한다. QR의 TTL과 PC 승인·인증서 검증 규칙은 수동 연결에도 그대로 적용된다.

예시의 값은 모두 자리표시자이며 실제 연결 정보는 커밋·스크린샷·로그에 남기지 않는다.

```json
{
  "type": "music-player-pair",
  "version": 1,
  "url": "https://<PRIVATE_IPV4>:40443",
  "serverId": "<UUID>",
  "fingerprint": "<SHA256_HEX>",
  "certificate": "<BASE64_DER_X509>",
  "invite": "<ONE_TIME_SECRET>"
}
```

동시에 한 건만 승인 대기할 수 있고 대기 시간은 2분이다. 새 QR을 만들면 사용하지 않은 이전 초대는 무효가 된다. 진행 중인 연결 요청이 있으면 먼저 처리해야 한다. 최대 등록 기기는 8대다. 사용자 취소·네트워크 단절로 승인 결과를 못 받은 경우, PC에서 남은 기기 항목을 해제하고 다시 연결할 수 있다.

## 구현된 API

| 요청 | 인증 | 응답 |
|---|---|---|
| `POST /api/v1/pair` | JSON의 일회용 `invite` | `202 {id, pollSecret}` |
| `GET /api/v1/pair/{id}` | `Authorization: Bearer <pollSecret>` | `200 {status: pending 또는 denied}` 또는 `200 {status: approved, token, deviceId, serverId}` |
| `GET /api/v1/status` | 기기별 Bearer 토큰 | `200 {version: 1, serverId, capabilities: [connection-test, library-sync], test: {size, sha256}}` |
| `GET /api/v1/test-file` | 기기별 Bearer 토큰 | 고정 테스트 바이트, `application/octet-stream`, Content-Length |
| `GET /api/v1/library` | 기기별 Bearer 토큰 | `version, serverId, revision, tracks, playlists, favorites, playback` |
| `GET /api/v1/files/{id}?revision={revision}` | 기기별 Bearer 토큰 | 등록된 음악 파일. `Range: bytes={offset}-` 지원, SHA-256 ETag |

pair 요청 본문은 `{invite, name}`이며 이름은 1~80자, 제어 문자를 허용하지 않는다. POST 본문은 최대 4 KiB다. 클라이언트는 상태 JSON을 최대 64 KiB, 테스트 파일을 최대 1 MiB로 제한한다.

테스트 파일은 `Music Player HTTPS connection test\n`을 8192번 반복한 286720바이트다. 폰은 크기와 SHA-256이 맞을 때만 앱 내부의 `connection-test.bin`으로 원자적으로 교체한다. 이 진단 API는 전체 재시도만 지원한다.

라이브러리 응답에는 디스크 경로와 file URL을 넣지 않는다. 음악은 `id, title, artist, album, duration, size, sha256, artwork`로 표현한다. PC는 표지를 128×128 JPEG로 축소하며, 폰은 라이브러리 JSON을 최대 32 MiB까지 허용한다. 존재하지 않거나 읽을 수 없는 파일은 목록에서 제외한다. 플리의 순서와 중복 ID를 유지한다. `playback`은 `{shuffle, repeat: off|all|one}`이다. revision은 공개 목록 전체의 SHA-256이다.

PC는 파일을 비동기 스트림으로 해시하고 크기·수정 시각·변경 시각이 같은 파일의 해시를 재사용한다. 기기별 최신 목록만 보관하며 다운로드는 그 목록의 ID와 revision으로만 가능하다. 등록이 해제됐거나 파일이 변경됐으면 409를 반환한다. 다른 revision·알 수 없는 ID·임의 경로는 파일을 제공하지 않는다. 다운로드 중 변경된 내용은 폰의 최종 해시 검사에서 거부된다.

폰은 전체 또는 선택 플리에 포함된 파일 중 아직 저장하지 않은 해시만 내려받는다. `files/music/{sha256}.part`에 기록하며, 중단 후 재시도 시 해당 해시의 부분 파일을 Range로 이어받고 기존 부분도 포함해 전체 해시를 검증한다. 검증 성공 후에만 파일을 원자적으로 확정한다. 모든 선택 파일이 준비된 뒤 목록 JSON을 AtomicFile로 저장한다. 실패·취소 시 이전 목록과 정상 음악을 유지한다. PC 삭제 사항은 다음 성공한 동기화에서 목록에 반영하되, 이미 저장한 파일을 자동 삭제하지 않는다. 저장 범위를 줄여도 기존 다운로드는 남는다.

앱을 다시 열면 권한이 있는 경우 1분 간격 제한으로 PC 변경을 확인한다. 파일 전송은 ‘지금 동기화’로 시작한다. 공통 셔플·반복 설정은 처음 동기화하거나 PC 값이 변경된 경우에 적용한다. 폰에서 바꾼 상태·재생 위치·대기열을 PC로 전송하지 않는다.

주요 오류는 `400 invalid_request/invalid_name`, `401 unauthorized`, `403 invalid_invite/pair_expired/forbidden/local_only`, `409 pair_busy`, `429 rate_limit/transfer_limit`, `404 not_found`, `500 internal_error`다. 알 수 없는 경로로 임의 파일에 접근할 수 없고 오류 응답에 디스크 경로·스택·인증정보를 넣지 않는다. 과도한 스트림 본문이나 연결 오류에서는 응답 없이 연결이 종료될 수 있다.

## 제한과 연결 해제

- 원격 IP당 분당 3000개 요청, 그중 새 연결 요청은 분당 10개까지 허용한다.
- 서버 연결 수는 최대 16개, 동시 파일 전송은 최대 2개, 라이브러리 생성은 한 건으로 제한한다. 헤더·요청·TLS 핸드셰이크에 시간 제한을 둔다.
- PC에서 ‘연결 해제’를 누르면 해당 토큰과 진행 중 전송을 차단한다. 이미 받은 파일을 원격 삭제하지 않는다.
- 폰의 ‘연결 해제’는 폰의 연결 정보만 지운다. PC 등록 항목은 PC에서 해제한다. 다운로드한 음악은 유지한다.
- 동기화는 앱이 살아 있는 동안 실행한다. 앱 강제 종료·OS 프로세스 종료 후 전송을 자동 재개하지 않으며 다음 동기화로 이어받는다. 백그라운드 다운로드 예약 기능은 없다.
- 음악 재생은 Media3 MediaSessionService와 ExoPlayer로 유지한다. 오디오 포커스·이어폰 분리를 처리하고 재생 위치·대기열·셔플·반복을 저장한다. 서비스는 자체 앱과 신뢰된 시스템 컨트롤러만 허용하며 음악 ID를 앱 내부의 검증된 파일로 다시 해석한다. 외부 URL을 재생하지 않는다.
- 알림에는 이전·재생/일시정지·다음과 셔플·반복 명령을 제공한다. 반복은 끔→전체→한 곡→끔 순서이며 앱과 상태를 공유한다. 버튼의 위치와 접힌 화면의 표시 개수는 Android/One UI가 결정한다. 잠금화면에서 다섯 버튼이 항상 펼쳐지는 것은 보장하지 않는다.

## 방화벽과 실기기 검증

Windows 인바운드 허용은 자동 변경하지 않는다. 개발용 규칙이 필요하면 사용자가 관리자 PowerShell에서 실행한다.

```powershell
& 'F:\Github\MusicPlayer\scripts\enable-android-sync-firewall.ps1'
```

이 스크립트는 현재 저장소의 Electron 실행 파일에 한해 Private 프로필·LocalSubnet·TCP 40443만 허용한다. 전체 방화벽을 끄지 않고 Public 프로필도 허용하지 않는다. 이미 같은 이름의 규칙이 있으면 수정하지 않는다. 제거 명령은 다음과 같다.

```powershell
Remove-NetFirewallRule -Name 'MusicPlayer-AndroidSync-Development'
```

이 규칙은 개발용 Electron 경로에만 적용된다. 향후 배포 EXE의 방화벽 처리는 별도로 확인해야 한다.

PC 자동 검사는 `npm test`에 포함한다. 실제 폰 검증은 `android/`에서 `:app:assembleDebug :app:assembleDebugAndroidTest -Pverification=true`로 두 APK를 빌드하고 USB 디버깅 폰을 한 대 연결한 뒤 루트에서 실행한다.

```powershell
node scripts/check-android-connection.cjs
node scripts/check-android-ui.cjs
```

이 검사는 `.verification` 식별자의 별도 앱과 테스트 APK를 설치하고 API 37 이상에서 로컬 네트워크 권한을 부여한다. 임시 PC 프로필·생성한 WAV·중복 곡 플리로 연결·해시·암호화 저장·인증서 거부·실제 음악 전송·중단 후 이어받기를 검사한다. 폰의 시스템 알림에서 추출한 토큰으로 셔플·반복·다음·재생/일시정지를 실행하고 Media3 상태를 확인한다. 동시에 PC WAV 재생과 서버 종료 시 재생 유지도 검사한다. UI 검사는 폰 잠금 해제가 필요하다. 개인 앱의 음악·기존 연결 설정은 사용하지 않는다. 카메라 광학 스캔과 사용자 권한 승인 화면은 자동 검사 범위가 아니다. 검증이 끝나면 `-Pverification=true` 없이 다시 빌드한 APK를 개인용으로 설치한다.

QR 사용성 보완 이후에는 PC QR이 잘리지 않고 원본 크기로 표시되는지와 전체 정보 복사도 검사한다. 별도 테스트 APK의 ZXing 디코더로 해당 화면 캡처와 회전 이미지를 판독하며, 잘못된 수동 입력에 구체적인 안내가 반환되는지 확인한다. 이 디지털 이미지 검사는 물리 카메라의 초점·반사·거리 조건을 대신 검증하지 않는다.
