package me.paolino.spotifast;

import android.app.Activity;
import android.content.*;
import android.os.IBinder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local track playback with Spotifast's shared timed lyrics parser. */
public final class PlayerActivity extends Activity {
    static { System.loadLibrary("spotifast_android"); }
    private static native String presetNames();
    private static native void setPreset(int index);
    static native String canonicalLink(String text);
    static native String parseLyrics(String text);
    private static final int AUDIO = 1, LYRICS = 2;
    private PlaybackService playback;
    private boolean bound;
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            playback = ((PlaybackService.LocalBinder) binder).service();
        }
        public void onServiceDisconnected(ComponentName name) { playback = null; }
    };
    private JSONArray lines;
    private int activeLine = -1, lyricRequest;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(3);
    private final android.util.LruCache<String,android.graphics.Bitmap> artwork = new android.util.LruCache<String,android.graphics.Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String k, android.graphics.Bitmap b) { return b.getByteCount(); }
    };
    private static final int BG=0xff121715, SURFACE=0xff202824, TEXT=0xfff4f7f5, MUTED=0xffa8b7af, GREEN=0xff55df94;
    private TextView status, words, miniTitle, miniSub, nowTitle, nowSub, elapsed, total;
    private Button play, miniPlay, nowPlay;
    private ImageView miniArt, nowArt;
    private SeekBar seek;
    private LinearLayout layout, mini, tabs, homeItems, searchItems, libraryItems, detailItems;
    private TextView homeStatus, searchStatus, libraryStatus, accountStatus, detailStatus, detailTitle;
    private final LinearLayout[] pages = new LinearLayout[6];
    private final TextView[] nav = new TextView[4];
    private ScrollView scroll;
    private int currentPage, lastPage, searchGeneration;
    private boolean busy, seeking, homeLoaded, libraryLoaded;
    private SpotifyAccount account, streaming;
    private EditText client;
    private JSONObject selectedTrack;
    private String lastUri = "", lastArt = "";
    private static final int HOME=0, SEARCH=1, LIBRARY=2, ACCOUNT=3, NOW=4, DETAIL=5;

    interface Request { String run() throws Exception; }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout v=new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private LinearLayout row() { LinearLayout v=new LinearLayout(this); v.setGravity(android.view.Gravity.CENTER_VERTICAL); return v; }
    private android.graphics.drawable.GradientDrawable shape(int color,int radius) {
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }
    private void pad(View v,int x,int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        t.setTypeface(android.graphics.Typeface.create("sans-serif",bold?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL));
        return t;
    }
    private TextView addText(LinearLayout parent,String value,int size,int color,boolean bold) {
        TextView t=text(value,size,color,bold); parent.addView(t,new LinearLayout.LayoutParams(-1,-2)); return t;
    }
    private void gap(LinearLayout parent,int n) { parent.addView(new View(this),new LinearLayout.LayoutParams(1,dp(n))); }
    private Button action(LinearLayout parent,String value,boolean primary,View.OnClickListener listener) {
        Button b=new Button(this); b.setAllCaps(false); b.setText(value); b.setTextSize(15);
        b.setTextColor(primary?BG:TEXT); b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setBackground(shape(primary?GREEN:SURFACE,24)); b.setMinHeight(dp(48)); pad(b,16,8);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(8); parent.addView(b,p); return b;
    }
    private EditText field(LinearLayout parent,String hint) {
        EditText e=new EditText(this); e.setSingleLine(); e.setTextColor(TEXT); e.setHintTextColor(MUTED);
        e.setTextSize(16); e.setHint(hint); e.setBackground(shape(SURFACE,12)); pad(e,16,12);
        parent.addView(e,new LinearLayout.LayoutParams(-1,dp(52))); return e;
    }
    private ImageView picture(int size) {
        ImageView i=new ImageView(this); i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        i.setBackground(shape(SURFACE,8)); i.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size))); return i;
    }
    private String imageUrl(JSONObject item) {
        if(item==null) return "";
        JSONObject album=item.optJSONObject("album");
        JSONArray arr=(album==null?item:album).optJSONArray("images");
        if(arr==null||arr.length()==0) return "";
        JSONObject img=arr.optJSONObject(Math.min(arr.length()-1,1));
        return img==null?"":img.optString("url");
    }
    private void image(ImageView view,String url) {
        view.setTag(url); view.setImageDrawable(null);
        if(url==null||!url.startsWith("https://")) return;
        android.graphics.Bitmap hit=artwork.get(url);
        if(hit!=null){view.setImageBitmap(hit);return;}
        if(images.isShutdown()) return;
        images.execute(()->{
            java.net.HttpURLConnection conn=null;
            try {
                conn=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();
                conn.setConnectTimeout(8000); conn.setReadTimeout(10000);
                conn.setInstanceFollowRedirects(false);
                if(conn.getResponseCode()!=200) return;
                try(InputStream in=conn.getInputStream()){
                    ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] buf=new byte[8192]; int n;
                    while((n=in.read(buf))!=-1){if(out.size()+n>4*1024*1024)return;out.write(buf,0,n);}
                    byte[] data=out.toByteArray();
                    android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds=true; android.graphics.BitmapFactory.decodeByteArray(data,0,data.length,o);
                    o.inSampleSize=1; while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>768)o.inSampleSize*=2;
                    o.inJustDecodeBounds=false;
                    android.graphics.Bitmap bitmap=android.graphics.BitmapFactory.decodeByteArray(data,0,data.length,o);
                    if(bitmap!=null){artwork.put(url,bitmap);runOnUiThread(()->{if(!isDestroyed()&&url.equals(view.getTag()))view.setImageBitmap(bitmap);});}
                }
            }catch(Exception ignored){}finally{if(conn!=null)conn.disconnect();}
        });
    }
    private String subtitle(JSONObject item) {
        if(item==null)return "";
        JSONArray ar=item.optJSONArray("artists");
        if(ar!=null){StringBuilder b=new StringBuilder();for(int i=0;i<ar.length();i++){JSONObject x=ar.optJSONObject(i);if(x!=null){if(b.length()>0)b.append(", ");b.append(x.optString("name"));}}return b.toString();}
        JSONObject owner=item.optJSONObject("owner");
        if(owner!=null)return owner.optString("display_name",owner.optString("id"));
        return item.optString("type","").equals("artist")?"Artista":"";
    }
    private void external(JSONObject item) {
        JSONObject urls=item.optJSONObject("external_urls"); String url=urls==null?"":urls.optString("spotify");
        if(url.isEmpty()){String uri=item.optString("uri");String[] p=uri.split(":");if(p.length==3)url="https://open.spotify.com/"+p[1]+"/"+p[2];}
        if(url.startsWith("https://open.spotify.com/"))try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(ActivityNotFoundException ignored){}
    }
    private void message(String value) { Toast.makeText(this,value,Toast.LENGTH_LONG).show(); }
    private void request(TextView target,Request job) {
        if(busy){message("Aguarde a solicitação atual.");return;}
        busy=true; target.setText("Carregando…");
        network.execute(()->{
            String result;
            try{result=job.run();}catch(Exception e){result=e instanceof IOException?e.getMessage():"Não foi possível concluir a solicitação.";}
            final String value=result;
            runOnUiThread(()->{busy=false;if(!isDestroyed())target.setText(value==null?"":value);});
        });
    }
    private JSONObject get(String path) throws Exception {
        return account.read(Uri.parse("https://api.spotify.com/v1/"+path));
    }
    private void playTrack(JSONObject item) {
        if(!streaming.hasGrant()){message("Autorize a reprodução na aba Conta (Spotify Premium).");showPage(ACCOUNT);return;}
        String uri=item.optString("uri");
        if(uri.isEmpty()){message("Faixa indisponível.");return;}
        selectedTrack=item; updateArtwork(item);
        request(currentPage==SEARCH?searchStatus:currentPage==LIBRARY?libraryStatus:currentPage==DETAIL?detailStatus:homeStatus,()->{
            String token=streaming.token();
            Intent open=new Intent(this,PlaybackService.class).setAction(PlaybackService.STREAM).putExtra("track",uri).putExtra("token",token);
            runOnUiThread(()->{if(!isDestroyed())startForegroundService(open);});
            return "";
        });
    }
    private void updateArtwork(JSONObject item) {
        String url=imageUrl(item);
        if(!url.equals(lastArt)){lastArt=url;image(miniArt,url);image(nowArt,url);}
    }
    private void renderItems(LinearLayout parent,JSONArray items,String unwrap) {
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            if(!unwrap.isEmpty()){
                JSONObject nested=item.optJSONObject(unwrap);
                if(nested==null&&unwrap.equals("item"))nested=item.optJSONObject("track");
                item=nested;
            }
            if(item==null||item.optString("name").isEmpty())continue;
            final JSONObject model=item;
            LinearLayout r=row();pad(r,0,8);
            ImageView cover=picture(56);r.addView(cover);image(cover,imageUrl(item));
            LinearLayout meta=column();pad(meta,12,0);
            TextView name=addText(meta,item.optString("name"),16,TEXT,true);name.setMaxLines(2);
            String sub=subtitle(item);if(!sub.isEmpty()){TextView small=addText(meta,sub,13,MUTED,false);small.setMaxLines(2);}
            r.addView(meta,new LinearLayout.LayoutParams(0,-2,1));
            TextView more=text("↗",20,MUTED,false);more.setGravity(android.view.Gravity.CENTER);more.setContentDescription("Abrir no Spotify");
            more.setOnClickListener(v->external(model));r.addView(more,new LinearLayout.LayoutParams(dp(48),dp(48)));
            r.setOnClickListener(v->openItem(model));
            r.setOnLongClickListener(v->{if(model.optString("uri").startsWith("spotify:track:"))message(playback!=null&&playback.enqueue(model.optString("uri"))?"Enviada à fila":"Inicie a reprodução primeiro.");else external(model);return true;});
            parent.addView(r,new LinearLayout.LayoutParams(-1,-2));
        }
    }
    private void openItem(JSONObject item) {
        String type=item.optString("type"),uri=item.optString("uri");
        if(type.equals("track")||uri.startsWith("spotify:track:")){playTrack(item);return;}
        String id=item.optString("id");
        if(!id.matches("[A-Za-z0-9]+")){external(item);return;}
        lastPage=currentPage;detailTitle.setText(item.optString("name"));detailItems.removeAllViews();
        detailStatus.setText("");showPage(DETAIL);
        String path;
        if(type.equals("album"))path="albums/"+id+"/tracks?limit=20";
        else if(type.equals("playlist"))path="playlists/"+id+"/items?limit=20";
        else if(type.equals("artist"))path="artists/"+id+"/albums?limit=20";
        else{external(item);return;}
        request(detailStatus,()->{
            JSONArray list=get(path).optJSONArray("items");
            if(list==null)throw new IOException("Conteúdo indisponível.");
            runOnUiThread(()->{if(!isDestroyed()){detailItems.removeAllViews();renderItems(detailItems,list,type.equals("playlist")?"item":"");}});
            return list.length()==0?"Nenhum item disponível.":"";
        });
    }
    private void section(LinearLayout parent,String title,JSONArray data,String unwrap) {
        if(data==null||data.length()==0)return;
        gap(parent,20);addText(parent,title,22,TEXT,true);renderItems(parent,data,unwrap);
    }
    private void requireAccount(TextView t) { t.setText("Conecte sua conta Spotify para carregar seu conteúdo."); }
    private void loadHome() {
        if(!account.hasGrant()){requireAccount(homeStatus);return;}
        if(busy)return;
        request(homeStatus,()->{
            JSONArray recent=null, saved=null;String errors="";
            try{recent=get("me/player/recently-played?limit=10").optJSONArray("items");}catch(Exception e){errors="Histórico indisponível. ";}
            try{saved=get("me/playlists?limit=10").optJSONArray("items");}catch(Exception e){errors+="Playlists indisponíveis. ";}
            final JSONArray r=recent,p=saved;
            runOnUiThread(()->{if(!isDestroyed()){homeItems.removeAllViews();section(homeItems,"Tocadas recentemente",r,"track");section(homeItems,"Suas playlists",p,"");homeLoaded=true;}});
            return errors.isEmpty()&&(r==null||r.length()==0)&&(p==null||p.length()==0)?"Nenhum conteúdo disponível na conta.":errors;
        });
    }
    private void loadLibrary(String kind) {
        if(!account.hasGrant()){requireAccount(libraryStatus);return;}
        if(busy)return;
        request(libraryStatus,()->{
            JSONArray list=get(kind.equals("track")?"me/tracks?limit=20":kind.equals("album")?"me/albums?limit=20":"me/playlists?limit=20").optJSONArray("items");
            if(list==null)throw new IOException("Biblioteca indisponível.");
            runOnUiThread(()->{if(!isDestroyed()){libraryItems.removeAllViews();renderItems(libraryItems,list,kind.equals("playlist")?"":kind);libraryLoaded=true;}});
            return list.length()==0?"Sua biblioteca está vazia nesta seção.":"";
        });
    }
    private void browse(String query,String type) {
        if(query.trim().isEmpty()){searchStatus.setText("Digite o que você quer ouvir.");return;}
        if(!account.hasGrant()){requireAccount(searchStatus);return;}
        if(busy)return;
        int generation=++searchGeneration;
        request(searchStatus,()->{
            Uri uri=Uri.parse("https://api.spotify.com/v1/search").buildUpon().appendQueryParameter("q",query.trim()).appendQueryParameter("type",type).appendQueryParameter("limit","10").build();
            JSONArray list=account.read(uri).getJSONObject(type+"s").getJSONArray("items");
            runOnUiThread(()->{if(!isDestroyed()&&generation==searchGeneration){searchItems.removeAllViews();renderItems(searchItems,list,"");}});
            return list.length()==0?"Nenhum resultado encontrado.":"";
        });
    }
    private void showPage(int selected) {
        if(selected<0||selected>=pages.length)selected=HOME;
        currentPage=selected;
        for(int i=0;i<pages.length;i++)pages[i].setVisibility(i==selected?View.VISIBLE:View.GONE);
        for(int i=0;i<nav.length;i++)nav[i].setTextColor(i==selected?GREEN:MUTED);
        mini.setVisibility(selected==NOW?View.GONE:View.VISIBLE);
        scroll.scrollTo(0,0);
        if(selected==HOME&&!homeLoaded)loadHome();
        if(selected==LIBRARY&&!libraryLoaded)loadLibrary("track");
        if(selected==ACCOUNT&&!busy)refreshAccount();
    }
    private void refreshAccount() {
        accountStatus.setText((account.hasGrant()?"Catálogo conectado":"Catálogo não conectado")+"\n"+(streaming.hasGrant()?"Reprodução autorizada":"Reprodução não autorizada"));
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        account=new SpotifyAccount(this,false);streaming=new SpotifyAccount(this,true);
        LinearLayout root=column();root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        LinearLayout container=column();pad(container,20,16);
        for(int i=0;i<pages.length;i++){pages[i]=column();container.addView(pages[i],new LinearLayout.LayoutParams(-1,-2));}
        scroll.addView(container);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout home=pages[HOME];addText(home,"Spotifast",34,GREEN,true);gap(home,12);addText(home,"Sua música, sem distrações.",17,MUTED,false);
        gap(home,16);homeStatus=addText(home,"",15,MUTED,false);
        action(home,"Conectar / gerenciar conta",true,v->showPage(ACCOUNT));action(home,"Atualizar início",false,v->loadHome());homeItems=column();home.addView(homeItems);
        LinearLayout search=pages[SEARCH];addText(search,"Pesquisar",32,TEXT,true);gap(search,16);EditText query=field(search,"O que você quer ouvir?");
        String[] kinds={"track","artist","album","playlist"};Spinner type=new Spinner(this);type.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"Músicas","Artistas","Álbuns","Playlists"}));search.addView(type,new LinearLayout.LayoutParams(-1,dp(48)));
        action(search,"Pesquisar",true,v->browse(query.getText().toString(),kinds[type.getSelectedItemPosition()]));
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v,id,event)->{if(id==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){browse(query.getText().toString(),kinds[type.getSelectedItemPosition()]);return true;}return false;});
        gap(search,12);searchStatus=addText(search,"",15,MUTED,false);searchItems=column();search.addView(searchItems);
        LinearLayout lib=pages[LIBRARY];addText(lib,"Sua biblioteca",32,TEXT,true);
        action(lib,"Músicas curtidas",false,v->loadLibrary("track"));action(lib,"Álbuns salvos",false,v->loadLibrary("album"));action(lib,"Playlists",false,v->loadLibrary("playlist"));
        gap(lib,12);libraryStatus=addText(lib,"",15,MUTED,false);libraryItems=column();lib.addView(libraryItems);
        LinearLayout settings=pages[ACCOUNT];addText(settings,"Conta",32,TEXT,true);gap(settings,12);
        accountStatus=addText(settings,"",16,MUTED,false);gap(settings,12);
        addText(settings,"Conecte o catálogo",22,TEXT,true);
        addText(settings,"Use um Client ID de um aplicativo Spotify autorizado. Cadastre este endereço de retorno no painel de desenvolvedores:",14,MUTED,false);
        addText(settings,SpotifyAccount.REDIRECT,14,GREEN,false);
        action(settings,"Abrir Spotify Developer Dashboard",false,v->startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://developer.spotify.com/dashboard"))));
        client=field(settings,"Client ID");client.setText(getPreferences(MODE_PRIVATE).getString("client_id",""));
        action(settings,"Entrar com Spotify",true,v->{String id=client.getText().toString().trim();request(accountStatus,()->{account.login(id,uri->runOnUiThread(()->startActivity(new Intent(Intent.ACTION_VIEW,uri))));getPreferences(MODE_PRIVATE).edit().putString("client_id",id).apply();runOnUiThread(()->{homeLoaded=false;libraryLoaded=false;});return "Catálogo conectado. Volte ao Início.";});});
        gap(settings,20);addText(settings,"Reprodução",22,TEXT,true);addText(settings,"A reprodução integrada exige Spotify Premium e autorização separada.",14,MUTED,false);
        action(settings,"Autorizar reprodução Spotify",true,v->request(accountStatus,()->{streaming.login(SpotifyAccount.PLAYBACK_CLIENT,uri->runOnUiThread(()->startActivity(new Intent(Intent.ACTION_VIEW,uri))));return "Reprodução autorizada.";}));
        action(settings,"Sair da conta",false,v->{startService(new Intent(this,PlaybackService.class).setAction(PlaybackService.STOP));streaming.logout();account.logout();getSharedPreferences("history",MODE_PRIVATE).edit().clear().apply();homeItems.removeAllViews();libraryItems.removeAllViews();searchItems.removeAllViews();detailItems.removeAllViews();selectedTrack=null;lastArt="";image(miniArt,"");image(nowArt,"");homeLoaded=false;libraryLoaded=false;refreshAccount();});
        gap(settings,24);addText(settings,"Áudio e preferências",22,TEXT,true);action(settings,"Abrir áudio local",false,v->pick(AUDIO));action(settings,"Importar letra (.lrc ou .txt)",false,v->pick(LYRICS));
        String[] presets=presetNames().split("\n");setPreset(getPreferences(MODE_PRIVATE).getInt("preset",0));
        action(settings,"Equalizador",false,v->new android.app.AlertDialog.Builder(this).setTitle("Equalizador").setSingleChoiceItems(presets,getPreferences(MODE_PRIVATE).getInt("preset",0),(dialog,index)->{setPreset(index);getPreferences(MODE_PRIVATE).edit().putInt("preset",index).apply();dialog.dismiss();}).show());
        LinearLayout now=pages[NOW];action(now,"‹ Voltar",false,v->showPage(lastPage>=0&&lastPage<4?lastPage:HOME));gap(now,16);addText(now,"Reproduzindo agora",24,TEXT,true);gap(now,18);
        nowArt=picture(280);LinearLayout.LayoutParams artP=new LinearLayout.LayoutParams(-1,dp(300));now.addView(nowArt,artP);
        gap(now,20);nowTitle=addText(now,"Nenhuma faixa selecionada",25,TEXT,true);nowSub=addText(now,"",16,MUTED,false);
        seek=new SeekBar(this);seek.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));now.addView(seek,new LinearLayout.LayoutParams(-1,-2));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar s){seeking=true;}public void onStopTrackingTouch(SeekBar s){if(playback!=null)playback.seek(s.getProgress());seeking=false;}public void onProgressChanged(SeekBar s,int p,boolean user){if(user)elapsed.setText(time(p));}});
        LinearLayout times=row();elapsed=text("0:00",13,MUTED,false);total=text("0:00",13,MUTED,false);times.addView(elapsed,new LinearLayout.LayoutParams(0,-2,1));times.addView(total);now.addView(times);
        LinearLayout controls=row();Button prev=transport("‹‹","Faixa anterior",v->{if(playback!=null)playback.previous();});nowPlay=transport("▶","Reproduzir ou pausar",v->{if(playback!=null)playback.toggle();});Button next=transport("››","Próxima faixa",v->{if(playback!=null)playback.next();});controls.addView(prev,new LinearLayout.LayoutParams(0,dp(60),1));controls.addView(nowPlay,new LinearLayout.LayoutParams(0,dp(60),1));controls.addView(next,new LinearLayout.LayoutParams(0,dp(60),1));now.addView(controls);
        status=addText(now,"",14,MUTED,false);words=addText(now,"",22,TEXT,true);play=nowPlay;
        action(now,"Abrir faixa no Spotify",false,v->{if(selectedTrack!=null)external(selectedTrack);});
        LinearLayout detail=pages[DETAIL];action(detail,"‹ Voltar",false,v->showPage(lastPage));detailTitle=addText(detail,"",28,TEXT,true);detailStatus=addText(detail,"",15,MUTED,false);detailItems=column();detail.addView(detailItems);
        mini=row();pad(mini,12,8);mini.setBackground(shape(SURFACE,14));miniArt=picture(48);mini.addView(miniArt);
        LinearLayout titles=column();pad(titles,12,0);miniTitle=addText(titles,"Nenhuma faixa",15,TEXT,true);miniTitle.setMaxLines(1);miniSub=addText(titles,"Escolha uma música",12,MUTED,false);miniSub.setMaxLines(1);mini.addView(titles,new LinearLayout.LayoutParams(0,-2,1));
        miniPlay=transport("▶","Reproduzir ou pausar",v->{if(playback!=null)playback.toggle();});mini.addView(miniPlay,new LinearLayout.LayoutParams(dp(48),dp(48)));mini.setOnClickListener(v->{lastPage=currentPage<4?currentPage:HOME;showPage(NOW);});LinearLayout.LayoutParams miniP=new LinearLayout.LayoutParams(-1,-2);miniP.setMargins(dp(10),dp(6),dp(10),dp(6));root.addView(mini,miniP);
        tabs=row();String[] labels={"⌂\nInício","⌕\nPesquisar","▤\nBiblioteca","◉\nConta"};for(int i=0;i<labels.length;i++){final int page=i;TextView t=text(labels[i],14,MUTED,true);t.setGravity(android.view.Gravity.CENTER);t.setOnClickListener(v->showPage(page));t.setContentDescription(labels[i].substring(labels[i].indexOf('\n')+1));nav[i]=t;tabs.addView(t,new LinearLayout.LayoutParams(0,dp(64),1));}root.addView(tabs);
        setContentView(root);showPage(state==null?(account.hasGrant()?HOME:ACCOUNT):state.getInt("page",HOME));
    }
    private Button transport(String glyph,String description,View.OnClickListener listener){Button b=new Button(this);b.setAllCaps(false);b.setText(glyph);b.setTextColor(GREEN);b.setTextSize(24);b.setContentDescription(description);b.setBackground(shape(SURFACE,24));b.setOnClickListener(listener);return b;}
    private String time(int ms){int s=Math.max(0,ms)/1000;return String.format(java.util.Locale.ROOT,"%d:%02d",s/60,s%60);}
    private void updatePlayer() {
        boolean ready=playback.ready(),playing=playback.playing();
        nowPlay.setEnabled(ready);miniPlay.setEnabled(ready);
        nowPlay.setText(playing?"Ⅱ":"▶");miniPlay.setText(playing?"Ⅱ":"▶");
        String meta=playback.metadata();
        if(meta!=null&&!meta.isEmpty())try{
            JSONObject active=new JSONObject(meta);String uri=active.optString("uri");
            if(!uri.equals(lastUri)){
                lastUri=uri;
                if(selectedTrack==null||!uri.equals(selectedTrack.optString("uri")))selectedTrack=active;
                if(account.hasGrant()&&uri.startsWith("spotify:track:")){
                    String id=uri.substring("spotify:track:".length());
                    if(id.matches("[A-Za-z0-9]+"))network.execute(()->{try{JSONObject item=get("tracks/"+id);runOnUiThread(()->{if(!isDestroyed()&&uri.equals(lastUri)){selectedTrack=item;updateArtwork(item);}});}catch(Exception ignored){}});
                }
                updateArtwork(selectedTrack);
            }
        }catch(JSONException ignored){}
        if(!ready&&(meta==null||meta.isEmpty())){lastUri="";selectedTrack=null;if(!lastArt.isEmpty()){lastArt="";image(miniArt,"");image(nowArt,"");}}
        String title=selectedTrack==null?(ready?"Áudio local":"Nenhuma faixa"):selectedTrack.optString("name","Faixa");
        String sub=selectedTrack==null?playback.status():subtitle(selectedTrack);
        if(sub.isEmpty())sub=playback.status();
        miniTitle.setText(title);nowTitle.setText(title);miniSub.setText(sub);nowSub.setText(sub);status.setText(playback.status());
        int duration=Math.max(0,playback.duration());int position=Math.max(0,playback.position());
        if(!seeking){seek.setMax(Math.max(1,duration));seek.setProgress(position);elapsed.setText(time(position));}
        total.setText(time(duration));seek.setEnabled(ready&&duration>0);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("page", currentPage);
    }

    private void pick(int kind) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(kind == AUDIO ? "audio/*" : "*/*");
        startActivityForResult(intent, kind);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (code == AUDIO) openAudio(uri);
        if (code == LYRICS) openLyrics(uri);
    }

    private void openAudio(Uri uri) {
        Intent open = new Intent(this, PlaybackService.class).setAction(PlaybackService.OPEN).setData(uri);
        startForegroundService(open);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (playback == null) { main.postDelayed(this, 300); return; }
            updatePlayer();
            if (lines != null) {
                int position = playback.position();
                int lo = 0, hi = lines.length();
                while (lo < hi) {
                    int mid = lo + (hi - lo) / 2;
                    if (lines.optJSONObject(mid).optLong("at_ms") <= position) lo = mid + 1;
                    else hi = mid;
                }
                if (activeLine != lo - 1) {
                    activeLine = lo - 1;
                    words.setText(lo == 0 ? "" : lines.optJSONObject(activeLine).optString("text"));
                }
            }
            main.postDelayed(this, playback.playing() ? 150 : 750);
        }
    };

    private void openLyrics(Uri uri) {
        int request = ++lyricRequest;
        files.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                int count;
                while ((count = input.read(block)) != -1) {
                    if (bytes.size() + count > 1024 * 1024) throw new IOException();
                    bytes.write(block, 0, count);
                }
                JSONObject lyrics = new JSONObject(parseLyrics(bytes.toString(StandardCharsets.UTF_8.name())));
                JSONArray parsed = lyrics.getJSONArray("lines");
                boolean timed = lyrics.getBoolean("synced");
                StringBuilder text = new StringBuilder();
                if (!timed) for (int i = 0; i < parsed.length(); i++)
                    text.append(parsed.getJSONObject(i).getString("text")).append('\n');
                runOnUiThread(() -> {
                    if (request != lyricRequest || isDestroyed()) return;
                    activeLine = -2;
                    lines = timed ? parsed : null;
                    words.setText(timed ? "Letra sincronizada carregada" : text.toString());
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && request == lyricRequest)
                        status.setText("Não foi possível ler a letra (limite de 1 MiB).");
                });
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
        main.post(tick);
    }

    @Override protected void onStop() {
        main.removeCallbacks(tick);
        if (bound) unbindService(connection);
        bound = false;
        playback = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        files.shutdownNow();
        network.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }
}
