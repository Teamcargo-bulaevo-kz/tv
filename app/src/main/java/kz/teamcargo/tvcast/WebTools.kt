package kz.teamcargo.tvcast

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream

/** Общие настройки WebView: блок рекламы/попапов и скрипт управления видео во всех фреймах. */
object WebTools {

    private val AD_HOSTS = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google",
        "popads.net", "popcash.net", "propellerads", "adsterra", "exoclick.com", "juicyads",
        "onclickads", "adcash", "hilltopads", "trafficjunky", "a-ads.com", "clickadu",
        "yandexadexchange", "an.yandex.ru", "adfox.ru", "mgid.com", "marketgid", "admixer",
        "betweendigital", "rtb.", "bidswitch", "taboola.com", "outbrain.com"
    )

    fun isAd(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return AD_HOSTS.any { h.contains(it) }
    }

    fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /**
     * Скрипт выполняется в КАЖДОМ фрейме (в т.ч. в iframe с плеером другого домена).
     * Команды передаются вниз по дереву фреймов через postMessage,
     * а статус видео — наверх в главный фрейм.
     */
    const val SCRIPT = """
(function(){
 if(window.__tvrApply) return;
 function vids(){ return Array.prototype.slice.call(document.querySelectorAll('video,audio')); }
 function main(){
   var v=vids(); if(!v.length) return null;
   for(var i=0;i<v.length;i++){ if(!v[i].paused) return v[i]; }
   v.sort(function(a,b){ return (b.videoWidth*b.videoHeight||0)-(a.videoWidth*a.videoHeight||0); });
   return v[0];
 }
 function input(e){ e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true})); }
 function apply(c){
  var v=main(); var e=document.activeElement;
  try{
   switch(c.cmd){
    case 'toggle': if(v){ if(v.paused) v.play(); else v.pause(); } break;
    case 'play': if(v) v.play(); break;
    case 'pause': case 'stop': if(v) v.pause(); break;
    case 'seek': if(v) v.currentTime=Math.max(0,v.currentTime+Number(c.value||0)); break;
    case 'seekto': if(v) v.currentTime=Number(c.value||0); break;
    case 'speed': if(v) v.playbackRate=Number(c.value||1); break;
    case 'fullscreen': if(v){ var f=v.requestFullscreen||v.webkitRequestFullscreen||v.webkitEnterFullscreen; if(f) f.call(v); } break;
    case 'text': if(e && ('value' in e) && e.tagName!=='IFRAME'){ e.value=(e.value||'')+c.value; input(e); } break;
    case 'backspace': if(e && ('value' in e) && e.value){ e.value=e.value.slice(0,-1); input(e); } break;
    case 'enter': if(e && e.tagName!=='IFRAME' && e!==document.body){
        ['keydown','keypress','keyup'].forEach(function(t){ e.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true})); });
        if(e.form){ if(e.form.requestSubmit) e.form.requestSubmit(); else e.form.submit(); }
      } break;
   }
  }catch(err){}
  for(var i=0;i<window.frames.length;i++){ try{ window.frames[i].postMessage({__tvr:c},'*'); }catch(x){} }
 }
 window.__tvrApply=apply;
 window.addEventListener('message',function(ev){
   var d=ev.data; if(!d) return;
   if(d.__tvr && ev.source===window.parent && window!==window.top) apply(d.__tvr);
   if(d.__tvrs && window===window.top) window.__tvrStatus=d.__tvrs;
 });
 setInterval(function(){
   var v=main(); if(!v || !v.duration) return;
   var s={p:v.currentTime,d:isFinite(v.duration)?v.duration:0,playing:!v.paused};
   if(window===window.top) window.__tvrStatus=s; else { try{ window.top.postMessage({__tvrs:s},'*'); }catch(x){} }
 },1000);
})();
"""

    @SuppressLint("SetJavaScriptEnabled")
    fun setup(web: WebView, desktop: Boolean) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true) // + onCreateWindow=false → попапы блокируются
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            if (desktop) userAgentString = Util.DESKTOP_UA
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(web, SCRIPT, setOf("*"))
            } catch (_: Exception) {
            }
        }
    }
}
