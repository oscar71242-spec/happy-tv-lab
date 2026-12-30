# happy-tv-lab

幸福電視階段 A2：毛孩主題與照片匯入的 Android TV 測試 App。

- 不註冊為主畫面、不自動啟動。
- 唯一的使用者權限是 INTERNET，只在「匯入照片」畫面接收同一 Wi-Fi 的手機照片；App 不會主動連到任何網站。
- 照片重新編碼後只存在 App 私有空間，不加入系統備份，可逐張或全部刪除。
- 傳輸是未加密的 HTTP，只適合在自己家裡的 Wi-Fi 使用。
- `scripts/verify_apk.py` 檢查權限、對外元件、偵錯旗標、主畫面與開機啟動；`scripts/no_outbound.py` 檢查沒有主動連線的程式。

背景與測試圖片皆為原創；私人照片不得放入本專案。

## 簽章與發布

專案與 GitHub Actions 都沒有正式金鑰。

1. 雲端建置並測試，產出 `release-files` 與核對碼。
2. 複審通過後，負責人在自己的 Windows 桌電用 `scripts/happytv.ps1` 簽章。
3. 負責人把簽章後的 `tv.apk`、`report.txt` 附在預發布頁。
4. `release-check.yml` 從公開網址重新下載核對；沒有通過就不要安裝。
