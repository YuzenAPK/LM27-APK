package party.lm27.app;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(LMUpdatePlugin.class);   // 앱 안 업데이트 (받기 · 설치 화면)
        LMWeb.init(this);                       // 바뀐 파일만 받는 업데이트: 받아 둔 파일 확인
        LMUpdatePlugin.applyOrient(this);       // 설정에서 고른 화면 방향 (자동 · 세로 · 가로)
        super.onCreate(savedInstanceState);
        bridge.setWebViewClient(new LMWebClient(bridge));   // 받아 둔 파일이 있는 경로는 APK 안 파일 대신 그것을 보여 준다
        if (LMWeb.active()) bridge.reload();                // 첫 화면이 기본 처리로 먼저 열렸을 수 있으니 다시 연다
    }
}
