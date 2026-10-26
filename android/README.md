# Music Player for Android

PC Music Player의 음악·플레이리스트·즐겨찾기를 폰에 저장해 오프라인으로 재생하는 개인용 앱이다. PC와 Android 소스는 같은 저장소에서 관리하며 직접 작성한 코드의 공개 라이선스는 루트 MIT를 따른다.

## 현재 구현

- 모든 음악·즐겨찾기·플리·PC 연동의 네 탭, 검색·제목/PC 순서 정렬, 곡 정보와 다음에 재생.
- 미니 플레이어·전체 재생 화면·탐색·재생 대기열. 플리 순서와 중복 곡을 유지한다.
- Media3 ExoPlayer와 MediaSessionService를 통한 로컬/백그라운드 재생, 오디오 포커스와 이어폰 분리 대응.
- 앱과 알림의 셔플·이전·재생/일시정지·다음·반복 제어. 반복은 끔→전체→한 곡→끔 순서다. 재생 위치·대기열·셔플·반복을 폰에 저장한다.
- PC 승인과 인증서 고정을 사용하는 HTTPS 연결, 전체 음악 또는 선택한 플리의 파일 다운로드.
- 크기·SHA-256 검증, 원자적 저장, 중단 후 Range 이어받기, 변경된 파일만 다운로드.
- 즐겨찾기·플리·셔플·반복의 PC 변경 반영. 폰의 재생 위치·대기열·조작 상태는 PC로 보내지 않는다.
- 앱을 다시 열 때 PC 변경 확인(최소 1분 간격), 버튼으로 동기화 시작·취소. 실패하면 기존 음악과 목록을 유지한다.

음악은 앱 내부 저장소에 보관하며 공유 저장소 권한을 사용하지 않는다. PC에서 삭제되거나 저장 범위에서 빠진 파일은 폰에서 자동 삭제하지 않는다. 즐겨찾기와 플리는 PC에서 편집한다.

## 사용 방법

1. 루트에서 `npm.cmd start`로 PC 앱을 실행한다. 기존 배포 EXE에는 이 작업이 포함되어 있지 않다.
2. PC 설정 → 안드로이드 연동에서 사설 주소를 선택하고 서버를 켠다.
3. 이미 연결한 폰은 그대로 사용한다. 처음 연결할 때는 PC에서 연결 QR을 만들고, 폰의 **PC 연동 → 연결 QR 스캔 → PC에 연결**을 누른다. Android 17 이상은 로컬 네트워크 권한을 허용하고 PC에서 요청을 승인한다.
4. QR을 못 읽으면 PC의 ‘수동 연결 정보 복사’로 복사한 **전체 JSON**을 폰에 붙여넣는다. 주소만 입력하면 연결되지 않는다.
5. 폰의 **PC 연동 → 지금 동기화**를 누른다. 일부 플리만 저장하려면 전체 음악 스위치를 끄고 PC 플리 목록을 불러온 다음 선택한다.
6. 동기화 완료 후 모든 음악·즐겨찾기·플리에서 재생한다. 화면을 끄거나 PC를 종료해도 저장된 음악은 재생한다.

PC와 폰은 서로 통신할 수 있는 같은 로컬 네트워크에 있어야 한다. PC는 유선이어도 된다. QR은 2분 동안 한 번만 사용할 수 있으며 Google 코드 스캐너 모듈 최초 준비에 인터넷이 필요할 수 있다. [Google 코드 스캐너 안내](https://developers.google.com/ml-kit/vision/barcode-scanning/code-scanner)

서버는 PC 앱 내부에서 실행하며 트레이에서는 유지되고 앱을 종료하면 함께 종료한다. 포트·방화벽·API·인증·저장 방식은 [동기화 프로토콜](../docs/sync-protocol.md)을 따른다.

## 빌드와 설치

Android Studio에서 `android/`를 연다. SDK Platform 37, Build-Tools 36.0.0과 Platform-Tools를 설치한다. SDK 위치는 로컬 `local.properties`에만 기록한다. AGP 9.2.1, Gradle 9.4.1, Compose 플러그인 2.3.10, Media3 1.11.1을 사용한다. 최소 API 26, 컴파일·대상 API 37, 앱 바이트코드는 Java 17이다.

`android/`에서 실행한다.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug :app:lintDebug
$adbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adbPath -d install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adbPath -d shell am start -n io.github.mistle0108.musicplayer/.MainActivity
```

개발용 APK이며 릴리스 서명·배포는 별도다. 토큰·인증서·개인키·서명 설정·SDK 경로·개인 음악·생성 APK는 공개 저장소에 넣지 않는다. Android에 FFmpeg는 포함하지 않는다. 외부 구성요소에는 각 구성요소의 라이선스가 적용된다.

## 실기기 검증

개인 앱 데이터를 보호하기 위해 검증용 APK는 별도 식별자 `.verification`을 사용한다. PC 앱을 트레이에서도 종료하고 USB 디버깅 폰을 한 대 연결한다. 화면 검사는 폰 잠금 해제가 필요하다.

```powershell
# android/에서 실행
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -Pverification=true
# 저장소 루트에서 실행
node scripts/check-android-connection.cjs
node scripts/check-android-ui.cjs
```

통신 검사는 임시 PC 프로필·생성 WAV·중복 항목 플리를 사용한다. QR 이미지 판독·수동 입력 검증·LAN HTTPS 승인·전송 크기와 해시·암호화 저장·잘못된 인증서 거부를 검사한다. 실제 음악 저장과 중단 후 이어받기, 앱을 뒤로 보낸 상태의 재생, 시스템 알림 토큰을 통한 셔플·반복·다음·재생/일시정지를 검증한다. 동시에 PC 재생도 유지되는지 확인한다.

UI 검사는 네 탭·플리의 중복 곡·전체 재생 화면·대기열·셔플/반복 상태를 확인하고 화면 캡처를 `android/.gradle/verification/`에 남긴다. 검증 후에는 **`-Pverification=true` 없이 다시 빌드**한 APK를 개인용으로 설치한다.

알림 배치 회귀 검사는 검증용 두 APK를 설치한 뒤 `adb -d shell am instrument -w -e class io.github.mistle0108.musicplayer.NotificationLayoutTest io.github.mistle0108.musicplayer.verification.test/androidx.test.runner.AndroidJUnitRunner`로 별도 실행한다. 갤럭시 S26의 빠른 설정 패널에서 생성한 테스트 음원 카드가 선택됐는지 확인하고 버튼을 직접 누른다. 한 곡·대기열 시작/끝·셔플 전환·반복 세 상태에서 다섯 버튼의 좌표가 유지되고 다음 곡 이동과 전체 반복이 동작하는지 검사한다. PC 서버나 개인 음악은 사용하지 않으며 폰 잠금 해제가 필요하다. 잠금화면의 실제 조작은 이 자동 검사 범위가 아니다.

이전·다음 명령은 앱과 알림에서 같은 서비스 명령으로 처리하며 항상 같은 슬롯으로 제공한다. 수동 이동은 PC처럼 반복 설정과 관계없이 처음/끝을 연결하고 이동한 곡을 재생한다. 셔플을 켜면 셔플 순서에 따라 이동하며, 이전 버튼은 곡 처음으로 되감는 대신 이전 항목으로 이동한다. 한 곡뿐이면 해당 곡을 다시 시작한다. 자동 곡 종료 시의 반복 설정은 그대로 유지한다. 한 곡 재생에서 다음 버튼이 빠지며 셔플·반복이 재배치되던 현상도 방지한다.

‘지금 재생 중’ 화면은 세로 스크롤 없이 앨범 크기를 남은 높이에 맞추며, 긴 제목은 두 줄까지 표시한다. 대기열은 재생 게이지 오른쪽 위의 아이콘으로 연다. 즐겨찾기 하트는 다홍색을 사용한다.

2026-10-22 갤럭시 S26(Android 17/API 37)에서 계측 검사 3개와 네 탭 UI 검사를 통과했다. 중단 후 이어받기·다운로드·백그라운드 재생·알림 제어를 확인했다. PC 테스트 23개, 개인용 APK 빌드와 Lint도 통과했다. Lint는 오류 0개·경고 9개다. 경고는 도구 업데이트 안내, SharedPreferences KTX 권장, 외부 컨트롤러 연결을 위해 공개한 MediaSessionService 안내이며 서비스의 onConnect에서 앱 UID/신뢰된 컨트롤러를 검증한다. 광학 QR 스캔과 실제 권한 승인 창 조작은 자동 검사 범위가 아니다.

## 남은 범위와 한계

- 전송 예약·주기적 백그라운드 동기화는 없다. OS가 앱을 종료하면 다음 동기화로 이어받는다.
- PC 파일의 직접 변경은 다시 동기화할 때 크기·시각·해시로 감지한다. 태그 표시는 PC 라이브러리에 저장된 메타데이터를 따른다.
- Android/One UI가 알림·잠금화면 버튼 배치와 접힌 상태의 표시 개수를 결정한다. 다섯 버튼이 모든 화면에서 항상 펼쳐지는 것은 보장하지 않는다.
- 재생 형식은 Android/Media3 지원 범위다. PC에서 재생되는 모든 코덱의 호환성을 보장하지 않으며 자동 변환은 없다.
- 대용량 라이브러리·장시간 재생·API 26 등 다른 OS의 실기기 검증과 릴리스 APK/PC 배포 패키지는 남아 있다. 라이브러리 JSON은 32 MiB로 제한한다.

[전체 기획](../plans/android-sync.md) · [승인한 화면 설계](../docs/android-wireframe.html) · [Media3 릴리스 정보](https://developer.android.com/jetpack/androidx/releases/media3) · [백그라운드 재생 안내](https://developer.android.com/media/media3/session/background-playback)
