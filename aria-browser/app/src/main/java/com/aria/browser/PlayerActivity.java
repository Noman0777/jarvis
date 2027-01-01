
package com.aria.browser;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.graphics.*;
import android.media.AudioManager;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Rational;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.*;
import androidx.media3.common.text.*;
import androidx.media3.common.util.*;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.source.*;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.AspectRatioFrameLayout;
import java.io.*;
import java.util.*;
/** MX Player-style player on Media3 ExoPlayer: HLS/DASH/MP4/WebM/MKV (device codecs). */
public class PlayerActivity extends AppCompatActivity {
  public static final String EXTRA_URL="url",EXTRA_TITLE="title",EXTRA_USER_AGENT="user_agent",EXTRA_COOKIE="cookie",EXTRA_REFERER="referer";
  private static final int ACCENT=Color.parseColor("#FF7A00");
  private ExoPlayer player; private PlayerView playerView;
  private TextView titleView,indicator,curTime,totTime,subtitleView;
  private SeekBar seek; private Button playBtn,speedBtn,unlockBtn,centerBtn;
  private LinearLayout topBar,bottomBar; private ProgressBar buffering;
  private boolean locked=false,controlsVisible=true,seeking=false,backgroundPlay=false,longSpeed=false;
  private float speed=1f,zoom=1f; private int aspect=0; private long abA=-1,abB=-1;
  private final Handler handler=new Handler(Looper.getMainLooper());
  private String videoUrl,videoTitle;
  private final List<long[]> cueTimes=new ArrayList<long[]>(); private final List<String> cueTexts=new ArrayList<String>();
  private final Runnable progress=new Runnable(){public void run(){updateProgress();handler.postDelayed(this,250);}};
  private final Runnable hideCtl=new Runnable(){public void run(){if(player!=null&&player.isPlaying()&&!locked)setControls(false);}};
  private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
  @Override protected void onCreate(Bundle b){super.onCreate(b);
    videoUrl=getIntent().getStringExtra(EXTRA_URL); videoTitle=getIntent().getStringExtra(EXTRA_TITLE);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    FrameLayout root=new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
    playerView=new PlayerView(this); playerView.setUseController(false); playerView.setKeepScreenOn(true);
    root.addView(playerView,new FrameLayout.LayoutParams(-1,-1));
    subtitleView=new TextView(this); subtitleView.setTextColor(Color.WHITE); subtitleView.setTextSize(17);
    subtitleView.setShadowLayer(4,2,2,Color.BLACK); subtitleView.setGravity(Gravity.CENTER);
    FrameLayout.LayoutParams sp=new FrameLayout.LayoutParams(-1,-2); sp.gravity=Gravity.BOTTOM; sp.bottomMargin=dp(86);
    root.addView(subtitleView,sp);
    indicator=new TextView(this); indicator.setTextColor(Color.WHITE); indicator.setTextSize(20); indicator.setTypeface(Typeface.DEFAULT_BOLD);
    indicator.setGravity(Gravity.CENTER); indicator.setBackgroundColor(Color.argb(140,0,0,0)); indicator.setPadding(dp(18),dp(10),dp(18),dp(10)); indicator.setVisibility(View.GONE);
    FrameLayout.LayoutParams ip=new FrameLayout.LayoutParams(-2,-2); ip.gravity=Gravity.CENTER; root.addView(indicator,ip);
    buffering=new ProgressBar(this); FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(dp(56),dp(56)); bp.gravity=Gravity.CENTER; root.addView(buffering,bp);
    centerBtn=btn("\u25B6"); centerBtn.setTextSize(34); centerBtn.setVisibility(View.GONE);
    FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(dp(84),dp(84)); cp.gravity=Gravity.CENTER; root.addView(centerBtn,cp);
    centerBtn.setOnClickListener(v->togglePlay());
    topBar=new LinearLayout(this); topBar.setOrientation(LinearLayout.HORIZONTAL); topBar.setGravity(Gravity.CENTER_VERTICAL);
    topBar.setBackgroundColor(Color.argb(160,0,0,0)); topBar.setPadding(dp(6),dp(6),dp(6),dp(6));
    Button back=btn("\u2190"); back.setOnClickListener(v->finish()); topBar.addView(back);
    titleView=new TextView(this); titleView.setText(videoTitle==null?"Video":videoTitle); titleView.setTextColor(Color.WHITE); titleView.setTextSize(16); titleView.setMaxLines(1);
    topBar.addView(titleView,new LinearLayout.LayoutParams(0,-2,1f));
    Button lock=btn("\uD83D\uDD12"); lock.setOnClickListener(v->{locked=true;setControls(false);unlockBtn.setVisibility(View.VISIBLE);toast("Screen lock");}); topBar.addView(lock);
    Button pip=btn("PiP"); pip.setOnClickListener(v->enterPip()); topBar.addView(pip);
    Button bg=btn("\u266B"); bg.setOnClickListener(v->{backgroundPlay=!backgroundPlay;toast(backgroundPlay?"Background play ON":"Background play OFF");}); topBar.addView(bg);
    Button shot=btn("\uD83D\uDCF7"); shot.setOnClickListener(v->screenshot(root)); topBar.addView(shot);
    FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(-1,-2); tp.gravity=Gravity.TOP; root.addView(topBar,tp);
    unlockBtn=btn("\uD83D\uDD13 Unlock"); unlockBtn.setVisibility(View.GONE);
    FrameLayout.LayoutParams up=new FrameLayout.LayoutParams(-2,-2); up.gravity=Gravity.TOP|Gravity.START; up.topMargin=dp(16); up.leftMargin=dp(16); root.addView(unlockBtn,up);
    unlockBtn.setOnClickListener(v->{locked=false;unlockBtn.setVisibility(View.GONE);setControls(true);});
    bottomBar=new LinearLayout(this); bottomBar.setOrientation(LinearLayout.VERTICAL);
    bottomBar.setBackgroundColor(Color.argb(160,0,0,0)); bottomBar.setPadding(dp(10),dp(4),dp(10),dp(8));
    LinearLayout seekRow=new LinearLayout(this); seekRow.setGravity(Gravity.CENTER_VERTICAL);
    curTime=tv("0:00"); totTime=tv("0:00"); seek=new SeekBar(this); seek.setMax(1000);
    seekRow.addView(curTime); seekRow.addView(seek,new LinearLayout.LayoutParams(0,-2,1f)); seekRow.addView(totTime);
    bottomBar.addView(seekRow);
    LinearLayout row=new LinearLayout(this); row.setGravity(Gravity.CENTER);
    Button rw=btn("-10s"); rw.setOnClickListener(v->seekBy(-10000)); row.addView(rw);
    playBtn=btn("\u275A\u275A"); playBtn.setTextSize(22); playBtn.setOnClickListener(v->togglePlay()); row.addView(playBtn);
    Button ff=btn("+10s"); ff.setOnClickListener(v->seekBy(10000)); row.addView(ff);
    speedBtn=btn("1.0x"); speedBtn.setOnClickListener(v->cycleSpeed()); row.addView(speedBtn);
    Button asp=btn("Fit"); asp.setOnClickListener(v->{aspect=(aspect+1)%3;asp.setText(new String[]{"Fit","Crop","Stretch"}[aspect]);
      playerView.setResizeMode(aspect==0?AspectRatioFrameLayout.RESIZE_MODE_FIT:aspect==1?AspectRatioFrameLayout.RESIZE_MODE_ZOOM:AspectRatioFrameLayout.RESIZE_MODE_FILL);}); row.addView(asp);
    Button audio=btn("Audio"); audio.setOnClickListener(v->trackDialog(C.TRACK_TYPE_AUDIO,"Audio track")); row.addView(audio);
    Button subs=btn("Sub"); subs.setOnClickListener(v->subtitleDialog()); row.addView(subs);
    Button ab=btn("A-B"); ab.setOnClickListener(v->abRepeat()); row.addView(ab);
    Button rot=btn("\u21BB"); rot.setOnClickListener(v->setRequestedOrientation(getRequestedOrientation()==ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE?ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)); row.addView(rot);
    bottomBar.addView(row);
    FrameLayout.LayoutParams btp=new FrameLayout.LayoutParams(-1,-2); btp.gravity=Gravity.BOTTOM; root.addView(bottomBar,btp);
    setContentView(root);
    setupGestures(root); initPlayer();
    seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
      public void onProgressChanged(SeekBar s,int p,boolean u){if(u&&player!=null&&player.getDuration()>0)curTime.setText(fmt(player.getDuration()*p/1000));}
      public void onStartTrackingTouch(SeekBar s){seeking=true;}
      public void onStopTrackingTouch(SeekBar s){seeking=false;if(player!=null&&player.getDuration()>0)player.seekTo(player.getDuration()*s.getProgress()/1000);scheduleHide();}});
  }
  private Button btn(String t){Button b=new Button(this);b.setText(t);b.setTextColor(Color.WHITE);b.setAllCaps(false);b.setBackgroundColor(Color.TRANSPARENT);b.setMinWidth(dp(48));return b;}
  private TextView tv(String t){TextView v=new TextView(this);v.setText(t);v.setTextColor(Color.WHITE);v.setTextSize(13);v.setPadding(dp(6),0,dp(6),0);return v;}
  private void toast(String m){Toast.makeText(this,m,Toast.LENGTH_SHORT).show();}
  private void initPlayer(){
    Map<String,String> headers=new HashMap<String,String>();
    String ua=getIntent().getStringExtra(EXTRA_USER_AGENT),cookie=getIntent().getStringExtra(EXTRA_COOKIE),ref=getIntent().getStringExtra(EXTRA_REFERER);
    if(cookie!=null&&cookie.length()>0)headers.put("Cookie",cookie);
    if(ref!=null&&ref.length()>0)headers.put("Referer",ref);
    DefaultHttpDataSource.Factory http=new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(headers);
    if(ua!=null&&ua.length()>0)http.setUserAgent(ua);
    DataSource.Factory ds=new DefaultDataSource.Factory(this,http);
    player=new ExoPlayer.Builder(this).build();
    playerView.setPlayer(player);
    MediaItem item=MediaItem.fromUri(Uri.parse(videoUrl==null?"":videoUrl));
    MediaSource src;
    String l=videoUrl==null?"":videoUrl.toLowerCase(Locale.US);
    if(l.contains(".m3u8"))src=new HlsMediaSource.Factory(ds).createMediaSource(item);
    else if(l.contains(".mpd"))src=new DashMediaSource.Factory(ds).createMediaSource(item);
    else src=new ProgressiveMediaSource.Factory(ds).createMediaSource(item);
    player.setMediaSource(src); player.prepare(); player.setPlayWhenReady(true);
    player.addListener(new Player.Listener(){
      public void onPlaybackStateChanged(int st){buffering.setVisibility(st==Player.STATE_BUFFERING?View.VISIBLE:View.GONE);
        if(st==Player.STATE_ENDED){playBtn.setText("\u25B6");centerBtn.setVisibility(View.VISIBLE);setControls(true);}}
      public void onIsPlayingChanged(boolean p){playBtn.setText(p?"\u275A\u275A":"\u25B6");centerBtn.setVisibility(p?View.GONE:View.VISIBLE);if(p)scheduleHide();}
      public void onPlayerError(PlaybackException e){buffering.setVisibility(View.GONE);
        new AlertDialog.Builder(PlayerActivity.this).setTitle("Video nahi chal saki")
        .setMessage("Ye format/codec phone par decode nahi ho saka (AC3/DTS jaisi awaz ya khaas codec ho sakta hai). Website par wapas ja kar wahin chala lein.\n\n"+e.getErrorCodeName())
        .setPositiveButton("Wapas", (d,w)->finish()).setNegativeButton("Dobara try",(d,w)->{player.prepare();player.setPlayWhenReady(true);}).show();}
      public void onCues(CueGroup cg){if(cueTexts.isEmpty()){StringBuilder sb=new StringBuilder();for(Cue c:cg.cues)if(c.text!=null)sb.append(c.text).append("\n");subtitleView.setText(sb.toString().trim());}}
    });
    handler.post(progress); scheduleHide();
  }
  private void togglePlay(){if(player==null)return;if(player.isPlaying())player.pause();else{player.play();scheduleHide();}}
  private void seekBy(long ms){if(player==null)return;long t=Math.max(0,player.getCurrentPosition()+ms);player.seekTo(t);showInd((ms>0?"+":"")+ (ms/1000)+"s  "+fmt(t));}
  private void cycleSpeed(){float[] sp={0.5f,0.75f,1f,1.25f,1.5f,2f};int i=0;for(int k=0;k<sp.length;k++)if(sp[k]==speed)i=k;speed=sp[(i+1)%sp.length];player.setPlaybackSpeed(speed);speedBtn.setText(speed+"x");showInd(speed+"x");}
  private void abRepeat(){if(player==null)return;if(abA<0){abA=player.getCurrentPosition();toast("A set: "+fmt(abA));}else if(abB<0){abB=player.getCurrentPosition();toast("A-B repeat: "+fmt(abA)+" - "+fmt(abB));}else{abA=-1;abB=-1;toast("A-B repeat off");}}
  private void trackDialog(int type,String title){
    if(player==null)return; Tracks tracks=player.getCurrentTracks(); List<String> names=new ArrayList<String>(); final List<Tracks.Group> groups=new ArrayList<Tracks.Group>(); final List<Integer> idx=new ArrayList<Integer>();
    for(Tracks.Group g:tracks.getGroups())if(g.getType()==type)for(int i=0;i<g.length;i++){Format f=g.getTrackFormat(i);names.add((f.label!=null?f.label:(f.language!=null?f.language:"Track"))+" "+(f.codecs!=null?f.codecs:"")+(g.isTrackSelected(i)?"  \u2713":""));groups.add(g);idx.add(i);}
    if(names.isEmpty()){toast(title+": koi track nahi mila");return;}
    new AlertDialog.Builder(this).setTitle(title).setItems(names.toArray(new CharSequence[0]),(d,w)->{
      player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setOverrideForType(new TrackSelectionOverride(groups.get(w).getMediaTrackGroup(),idx.get(w))).build());}).show();
  }
  private void subtitleDialog(){
    new AlertDialog.Builder(this).setTitle("Subtitles").setItems(new CharSequence[]{"Embedded subtitle track","External .srt file load karein","Subtitles off"},(d,w)->{
      if(w==0)trackDialog(C.TRACK_TYPE_TEXT,"Subtitle track");
      else if(w==1){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");startActivityForResult(i,2001);}
      else{cueTimes.clear();cueTexts.clear();subtitleView.setText("");
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true).build());}}).show();
  }
  @Override protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);
    if(req==2001&&res==RESULT_OK&&data!=null&&data.getData()!=null){try{
      InputStream in=getContentResolver().openInputStream(data.getData());BufferedReader r=new BufferedReader(new InputStreamReader(in,"UTF-8"));
      cueTimes.clear();cueTexts.clear();String line;long[] times=null;StringBuilder txt=new StringBuilder();
      while((line=r.readLine())!=null){if(line.contains("-->")){String[] p=line.split("-->");times=new long[]{parseSrt(p[0]),parseSrt(p[1])};txt=new StringBuilder();}
        else if(line.trim().length()==0){if(times!=null&&txt.length()>0){cueTimes.add(times);cueTexts.add(txt.toString().trim());}times=null;}
        else if(times!=null&&!line.trim().matches("\\d+"))txt.append(line).append("\n");}
      r.close();toast("Subtitle load ho gaya: "+cueTexts.size()+" lines");
    }catch(Exception e){toast("Subtitle file nahi parhi gayi");}}}
  private long parseSrt(String s){try{s=s.trim().replace(',','.');String[] p=s.split(":");double sec=Double.parseDouble(p[2]);return (long)((Long.parseLong(p[0])*3600+Long.parseLong(p[1])*60)*1000+sec*1000);}catch(Exception e){return 0;}}
  private void enterPip(){try{PictureInPictureParams.Builder b=new PictureInPictureParams.Builder();b.setAspectRatio(new Rational(16,9));enterPictureInPictureMode(b.build());}catch(Exception e){toast("PiP is device par nahi chala");}}
  @Override public void onUserLeaveHint(){super.onUserLeaveHint();if(player!=null&&player.isPlaying()&&!backgroundPlay)enterPip();}
  private void screenshot(View root){try{Bitmap bmp=Bitmap.createBitmap(root.getWidth(),root.getHeight(),Bitmap.Config.ARGB_8888);
    PixelCopy.request(getWindow(),bmp,res->{if(res==PixelCopy.SUCCESS){try{ContentValues cv=new ContentValues();cv.put(MediaStore.Images.Media.DISPLAY_NAME,"aria-"+System.currentTimeMillis()+".png");cv.put(MediaStore.Images.Media.MIME_TYPE,"image/png");cv.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/ARIA Browser");
      Uri u=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);OutputStream o=getContentResolver().openOutputStream(u);bmp.compress(Bitmap.CompressFormat.PNG,100,o);o.close();toast("Screenshot save ho gaya");}catch(Exception e){toast("Screenshot save nahi hua");}}else toast("Screenshot nahi liya ja saka");},handler);
  }catch(Exception e){toast("Screenshot nahi liya ja saka");}}
  private void setupGestures(View root){
    final GestureDetector gd=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
      public boolean onSingleTapConfirmed(MotionEvent e){if(!locked)setControls(!controlsVisible);return true;}
      public boolean onDoubleTap(MotionEvent e){if(locked)return true;if(e.getX()<root.getWidth()/3)seekBy(-10000);else if(e.getX()>root.getWidth()*2/3)seekBy(10000);else togglePlay();return true;}
      public void onLongPress(MotionEvent e){if(!locked&&player!=null){longSpeed=true;player.setPlaybackSpeed(2f);showInd("2x");}}
      public boolean onScroll(MotionEvent e1,MotionEvent e2,float dx,float dy){
        if(locked||e1==null)return true;float totalX=e2.getX()-e1.getX(),totalY=e2.getY()-e1.getY();
        if(Math.abs(totalX)>Math.abs(totalY)*1.5&&Math.abs(totalX)>dp(30)&&player!=null&&player.getDuration()>0){
          long target=Math.max(0,Math.min(player.getDuration(),player.getCurrentPosition()+(long)(totalX/root.getWidth()*60000)));
          showInd(fmt(target)+" / "+fmt(player.getDuration()));seekTarget=target;seekPending=true;
        }else if(Math.abs(totalY)>dp(24)){
          if(e1.getX()<root.getWidth()/2){float br=getWindow().getAttributes().screenBrightness;if(br<0)br=0.5f;br=Math.max(0.01f,Math.min(1f,br-totalY/root.getHeight()));WindowManager.LayoutParams lp=getWindow().getAttributes();lp.screenBrightness=br;getWindow().setAttributes(lp);showInd("Brightness "+(int)(br*100)+"%");}
          else{AudioManager am=(AudioManager)getSystemService(Context.AUDIO_SERVICE);int max=am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);int cur=am.getStreamVolume(AudioManager.STREAM_MUSIC);int nv=Math.max(0,Math.min(max,cur+(totalY<0?1:-1)));am.setStreamVolume(AudioManager.STREAM_MUSIC,nv,0);showInd("Volume "+(int)(nv*100f/max)+"%");}
        }return true;}
    });
    final ScaleGestureDetector sg=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
      public boolean onScale(ScaleGestureDetector d){zoom=Math.max(1f,Math.min(3f,zoom*d.getScaleFactor()));playerView.setScaleX(zoom);playerView.setScaleY(zoom);showInd("Zoom "+String.format(Locale.US,"%.1f",zoom)+"x");return true;}});
    root.setOnTouchListener((v,e)->{sg.onTouchEvent(e);gd.onTouchEvent(e);
      if(e.getAction()==MotionEvent.ACTION_UP||e.getAction()==MotionEvent.ACTION_CANCEL){
        if(longSpeed){longSpeed=false;player.setPlaybackSpeed(speed);hideInd();}
        if(seekPending&&player!=null){player.seekTo(seekTarget);seekPending=false;hideInd();}}
      return true;});
  }
  private long seekTarget=0; private boolean seekPending=false;
  private void showInd(String t){indicator.setText(t);indicator.setVisibility(View.VISIBLE);}
  private void hideInd(){handler.postDelayed(()->indicator.setVisibility(View.GONE),600);}
  private void setControls(boolean show){controlsVisible=show;topBar.setVisibility(show?View.VISIBLE:View.GONE);bottomBar.setVisibility(show?View.VISIBLE:View.GONE);if(show)scheduleHide();}
  private void scheduleHide(){handler.removeCallbacks(hideCtl);handler.postDelayed(hideCtl,3500);}
  private String fmt(long ms){long s=ms/1000;return String.format(Locale.US,"%d:%02d",s/60,s%60);}
  private void updateProgress(){if(player==null)return;long pos=player.getCurrentPosition(),dur=player.getDuration();
    if(abA>=0&&abB>abA&&pos>=abB)player.seekTo(abA);
    if(!seeking){curTime.setText(fmt(pos));if(dur>0){totTime.setText(fmt(dur));seek.setProgress((int)(pos*1000/dur));seek.setSecondaryProgress((int)(player.getBufferedPosition()*1000/dur));}}
    if(!cueTexts.isEmpty()){String t="";for(int i=0;i<cueTimes.size();i++)if(pos>=cueTimes.get(i)[0]&&pos<=cueTimes.get(i)[1]){t=cueTexts.get(i);break;}subtitleView.setText(t);}}
  @Override protected void onPause(){super.onPause();if(player!=null&&!backgroundPlay&&!isInPictureInPictureMode())player.pause();}
  @Override protected void onDestroy(){handler.removeCallbacks(progress);if(player!=null)player.release();super.onDestroy();}
}
