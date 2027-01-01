package com.aria.browser;
import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
/** EasyList+EasyPrivacy powered blocker: 106k domains, URL patterns, cosmetic CSS. */
public final class AdBlocker {
  private static Set<String> domains; private static List<String> patterns; private static String cosmeticCss;
  public static final AtomicInteger blockedCount=new AtomicInteger(0);
  public static final AtomicInteger pageBlocked=new AtomicInteger(0);
  private static final String[] ALLOW={"google.com","youtube.com","facebook.com","whatsapp.com","googlevideo.com","ytimg.com","gstatic.com","googleapis.com","daraz.pk","wikipedia.org","github.com","x.com","twitter.com"};
  private static final String[] REDIRECT_HINTS={"popunder","popads","onclickads","adsterra","propellerads","hilltopads","exoclick","juicyads","trafficjunky","clickadu","adcash","revcontent","taboola","outbrain","mgid","ziddu","shorte","linkvertise","adf.ly","bc.vc","ouo.io","exe.io","gplinks","droplink","fc.lc","za.gl","clk.sh","ad-maven","monetag","richads","pushwhy","notifpush","inpagepush","vignette","interstitial"};
  public static synchronized void init(Context c){
    if(domains!=null) return; domains=new HashSet<String>(); patterns=new ArrayList<String>();
    try{ BufferedReader r=new BufferedReader(new InputStreamReader(c.getAssets().open("adblock_domains.txt"),"UTF-8")); String l; while((l=r.readLine())!=null){l=l.trim(); if(l.length()>0)domains.add(l);} r.close(); }catch(Exception e){}
    try{ BufferedReader r=new BufferedReader(new InputStreamReader(c.getAssets().open("adblock_patterns.txt"),"UTF-8")); String l; while((l=r.readLine())!=null){l=l.trim(); if(l.length()>5)patterns.add(l);} r.close(); }catch(Exception e){}
    StringBuilder sb=new StringBuilder();
    try{ BufferedReader r=new BufferedReader(new InputStreamReader(c.getAssets().open("adblock_cosmetic.txt"),"UTF-8")); String l; int n=0; while((l=r.readLine())!=null&&n<2500){l=l.trim(); if(l.length()>0&&l.length()<100){ if(n>0)sb.append(','); sb.append(l); n++; }} r.close(); }catch(Exception e){}
    cosmeticCss=sb.toString();
  }
  public static int ruleCount(){ return domains==null?0:domains.size()+patterns.size(); }
  private static boolean allowed(String host){ for(String a:ALLOW) if(host.equals(a)||host.endsWith("."+a)) return true; return false; }
  public static boolean isAdHost(String host){
    if(host==null) return false; host=host.toLowerCase(Locale.US);
    if(allowed(host)) return false;
    if(domains!=null){ String h=host; while(true){ if(domains.contains(h)) return true; int i=h.indexOf('.'); if(i<0)break; h=h.substring(i+1); if(h.indexOf('.')<0)break; } }
    for(String hint:REDIRECT_HINTS) if(host.contains(hint)) return true;
    return false;
  }
  public static boolean isAdUrl(Uri uri){
    if(uri==null) return false; String host=uri.getHost();
    if(isAdHost(host)){ blockedCount.incrementAndGet(); pageBlocked.incrementAndGet(); return true; }
    if(host!=null&&allowed(host.toLowerCase(Locale.US))) return false;
    String url=uri.toString().toLowerCase(Locale.US);
    if(patterns!=null) for(String p:patterns){ if(url.contains(p)){ blockedCount.incrementAndGet(); pageBlocked.incrementAndGet(); return true; } }
    return false;
  }
  public static boolean isRedirectAd(String url){
    if(url==null) return false; try{ Uri u=Uri.parse(url); if(isAdHost(u.getHost())) return true; }catch(Exception e){}
    String l=url.toLowerCase(Locale.US); for(String h:REDIRECT_HINTS) if(l.contains(h)) return true; return false;
  }
  public static WebResourceResponse emptyResponse(){
    return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
  }
  public static String cosmeticJs(){
    String css=(cosmeticCss==null?"":cosmeticCss.replace("\\","\\\\").replace("'","\\'"));
    return "(function(){if(window.__ariaCosmetic)return;window.__ariaCosmetic=1;"
      +"var css='"+css+"';"
      +"var extra='.adsbygoogle,ins.adsbygoogle,[id^=\"google_ads\"],[id*=\"-ad-\"],[class*=\"ad-banner\"],[class*=\"banner-ad\"],[class*=\"sticky-ad\"],[id*=\"sticky-ad\"],[class*=\"popunder\"],iframe[src*=\"doubleclick\"],iframe[src*=\"googlesyndication\"],div[class*=\"sponsored\"],.taboola,.outbrain,.mgid,.revcontent';"
      +"var st=document.createElement('style');st.textContent=(css?css+',':'')+extra+'{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;}';"
      +"(document.head||document.documentElement).appendChild(st);"
      +"function clean(){try{var els=document.querySelectorAll('div,iframe,a');for(var i=0;i<els.length;i++){var e=els[i],s=getComputedStyle(e),r=e.getBoundingClientRect();"
      +"if((s.position==='fixed'||s.position==='absolute')&&parseInt(s.zIndex||0)>9000&&r.width>innerWidth*0.8&&r.height>innerHeight*0.5&&(parseFloat(s.opacity)<0.05||s.backgroundColor==='rgba(0, 0, 0, 0)')){e.remove();}"
      +"if(e.tagName==='IFRAME'&&/doubleclick|googlesyndication|adservice|popads|propeller|adsterra|exoclick/i.test(e.src||'')){e.remove();}}"
      +"document.querySelectorAll('ins.adsbygoogle').forEach(function(e){e.remove()});}catch(x){}}"
      +"clean();new MutationObserver(function(){clean()}).observe(document.documentElement,{childList:true,subtree:true});"
      +"setInterval(clean,2500);})();";
  }
  public static final String CLICK_GUARD_JS=
    "(function(){if(window.__ariaGuard)return;window.__ariaGuard=1;window.__ariaVideoClick=0;"
    +"document.addEventListener('click',function(e){var t=e.target;while(t){if(t.tagName==='VIDEO'||(t.className&&/play|video/i.test(String(t.className)))){window.__ariaVideoClick=Date.now();break;}t=t.parentElement;}},true);"
    +"var origOpen=window.open;window.open=function(u){try{if(Date.now()-window.__ariaVideoClick<1500){return null;}if(u&&/popunder|popads|onclickads|adsterra|propeller|exoclick|hilltop|clickadu|monetag|ad-maven/i.test(String(u))){return null;}}catch(x){}return null;};"
    +"document.addEventListener('click',function(e){var a=e.target.closest?e.target.closest('a'):null;if(a&&a.target==='_blank'&&Date.now()-window.__ariaVideoClick<1500){e.preventDefault();e.stopPropagation();}},true);"
    +"try{Object.defineProperty(window,'onbeforeunload',{set:function(){},get:function(){return null}});}catch(x){}"
    +"if(window.Notification&&Notification.requestPermission){Notification.requestPermission=function(){return Promise.resolve('denied')};}"
    +"})();";
}
