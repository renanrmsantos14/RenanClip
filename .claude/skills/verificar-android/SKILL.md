---
name: verificar-android
description: Verifica o app Android do RenanClip (compila, instala no emulador e prova o cartão de envio do tile e do Compartilhar). Use antes de commit ou PR que mexa em android/.
---

# Verificar Android (RenanClip)

Rode em ordem; pare no primeiro vermelho. Nunca imprima chaves nem keystore; o APK debug não usa a chave de release.

## 1. Compilar e testar o núcleo Kotlin
```
cd android && export JAVA_HOME=$HOME/dev/jdk17 ANDROID_HOME=$HOME/Android/Sdk
./gradlew --offline -q assembleDebug testDebugUnitTest 2>&1 | tail -15
```
Esperado: sem saída de erro e `app/build/outputs/apk/debug/app-debug.apk`. Os testes cobrem protocolo e vetores cruzados com o Rust (`docs/vetores.json`).

## 2. Emulador (AVD `rdtest`, Android 34) sem janela
Confira `free -m` antes (abaixo de ~4 GB disponíveis, não suba). Guarde o PID e pare com `adb emu kill`, nunca por nome.
```
nohup ~/Android/Sdk/emulator/emulator -avd rdtest -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -memory 2048 >/tmp/emu.log 2>&1 &
export PATH=$PATH:$HOME/Android/Sdk/platform-tools
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 5; done
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant app.renanclip android.permission.POST_NOTIFICATIONS
adb shell am start -n app.renanclip/.MainActivity; sleep 4; adb shell input keyevent KEYCODE_HOME
```

## 3. Cartão de envio (Compartilhar)
Sem aparelho pareado o resultado é "Salvo no histórico" (ícone `!` âmbar). Capture quadros rápidos dentro do aparelho (o `screencap` pelo `adb exec-out` é lento demais):
```
adb shell "am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'teste do cartao' -n app.renanclip/.ShareActivity >/dev/null; for i in 01 02 03 04 05 06 07 08 09 10 11 12; do screencap /sdcard/s\$i.raw; done"
```
Cada `.raw` é um cabeçalho de 16 bytes + RGBA 1080x2340; converta com PIL (`Image.frombytes("RGBA",(1080,2340),b[16:])`) e recorte a faixa y=1860..2140. Esperado: o cartão entra de baixo, mostra "Enviando…" com o arco girando por ao menos ~400 ms, vira o resultado e some sozinho em ~2,8 s (1,5 s no sucesso). Toque no cartão fecha na hora e o resultado ainda aparece em toast.
Estados ✓ (Enviado) e ✕ (Não enviado) só ocorrem com aparelho pareado ou erro real; para ver o desenho, use um patch temporário em `ShareActivity` que chame `card.finish(SendResult(Outcome.SENT, ...))` com `Thread.sleep(1200)` antes, e reverta antes do commit.

## 4. Tile
Adicionar o tile "Enviar área de transferência" exige edição manual do painel; sem isso, valide só o Compartilhar e diga que o tile não foi provado.

## 5. Atualização pelo GitHub (faixa "Nova versão")
Para a faixa aparecer, compile com `version.json` uma versão abaixo do último release (ex.: 0.0.6) e reverta o arquivo logo depois. Ao abrir o app: "Nova versão vX · Atualizar". Libere a instalação com `adb shell appops set app.renanclip REQUEST_INSTALL_PACKAGES allow`, toque em Atualizar: "Baixando vX · N%", o APK fica em `cache/clip/update` (`adb shell run-as app.renanclip ls cache/clip/update`) e abre o instalador ("Do you want to update this app?"). Não confirme: o APK de release tem outra assinatura que o debug e falha. Se aparecer "System UI isn't responding" (emulador lento), toque em Wait e repita.

## Não provado no emulador
Serviço em segundo plano sob Doze/economia de bateria, pareamento real, tile no aparelho do usuário, instalação real da atualização (exige APK com a mesma assinatura).
