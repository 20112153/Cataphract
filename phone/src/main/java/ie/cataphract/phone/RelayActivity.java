package ie.cataphract.phone;
import android.app.Activity;
import android.os.Bundle;
import android.os.Build;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.*;
import android.view.View;
import java.net.*;
import java.util.*;

public final class RelayActivity extends Activity {
 private final int GREEN=0xff5effa2,PURPLE=0xffc977ff,WHITE=0xffedf2f8,MUTED=0xffaeb9c4;
 private TextView info;
 private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 private GradientDrawable glass(int a,int b,int edge,int r){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});g.setCornerRadius(dp(r));g.setStroke(dp(1),edge);return g;}
 private TextView label(String t,int size,int color){TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(4),0,dp(4));return v;}
 private LinearLayout panel(LinearLayout root,String kicker,String title,int accent){LinearLayout p=new LinearLayout(this);p.setOrientation(LinearLayout.VERTICAL);p.setPadding(dp(16),dp(15),dp(16),dp(16));p.setBackground(glass(0xff171822,0xff080b10,accent&0x88ffffff,16));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(12);root.addView(p,lp);TextView k=label(kicker,11,accent);k.setLetterSpacing(.15f);p.addView(k);TextView t=label(title,21,WHITE);t.setTypeface(null,Typeface.BOLD);p.addView(t);return p;}
 private void button(LinearLayout p,String text,boolean primary,Runnable run){Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(15);b.setMinHeight(dp(52));b.setTextColor(primary?0xff06190e:WHITE);b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),primary?glass(GREEN,0xff20bd79,GREEN,12):glass(0xff20212a,0xff0a0c12,PURPLE&0x88ffffff,12),null));b.setOnClickListener(v->run.run());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);p.addView(b,lp);}
 private void settings(String action){try{startActivity(new Intent(action));}catch(Exception e){startActivity(new Intent(Settings.ACTION_SETTINGS));}}
 private String addresses(){ArrayList<String> a=new ArrayList<>();try{Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();while(all.hasMoreElements()){NetworkInterface i=all.nextElement();if(!i.isUp()||i.isLoopback())continue;String name=i.getName();if(!name.startsWith("wlan")&&!name.startsWith("wifi")&&!name.startsWith("eth"))continue;Enumeration<InetAddress> ad=i.getInetAddresses();while(ad.hasMoreElements()){InetAddress v=ad.nextElement();if(v instanceof Inet4Address && !v.isLoopbackAddress())a.add(v.getHostAddress());}}}catch(Exception ignored){}return a.isEmpty()?"Not available; check Wi-Fi settings":String.join(", ",a);}
 private String report(){return "Model: "+Build.MANUFACTURER+" "+Build.MODEL+"\nAndroid: "+Build.VERSION.RELEASE+" (API "+Build.VERSION.SDK_INT+")\nLocal Wi-Fi address: "+addresses()+"\nWireless debugging: check Developer options for authoritative state.\nAccess is controlled by Android ADB pairing. No remote server is running.";}
 @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().setStatusBarColor(0xff08090e);getWindow().setNavigationBarColor(0xff08090e);
 LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(16),dp(12),dp(16),dp(24));root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xff13091e,0xff050b0a,0xff030408}));
 LinearLayout hero=panel(root,"S Y S T E M  /  R E L A Y","RELAY / DEVICE LINK",PURPLE);
 ImageView mark=new ImageView(this);mark.setImageResource(R.drawable.phoenix_mark);mark.setScaleType(ImageView.ScaleType.FIT_CENTER);mark.setContentDescription("Purple phoenix");LinearLayout.LayoutParams im=new LinearLayout.LayoutParams(dp(140),dp(90));im.gravity=Gravity.CENTER;hero.addView(mark,im);hero.addView(label("Integrated phone management bridge • user-authorised ADB",14,MUTED));
 LinearLayout connection=panel(root,"01  //  CONNECTION","Pair your phone",GREEN);
 String version="Unknown";try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception ignored){}connection.addView(label("Cataphract build "+version,14,GREEN));info=label(report(),14,WHITE);connection.addView(info);
 button(connection,"Open Developer options",true,()->settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
 button(connection,"Back to Cataphract",false,()->finish());
 connection.addView(label("Enable Wireless debugging, then choose Pair device with pairing code. Pair with your RDC laptop on the same Wi-Fi. Do not share the pairing code publicly. If Developer options is unavailable, enable it in About phone first.",14,MUTED));
 button(connection,"Open Wi-Fi settings",false,()->settings(Settings.ACTION_WIFI_SETTINGS));
 button(connection,"Refresh device details",false,()->info.setText(report()));
 button(connection,"Copy non-secret connection details",false,()->{ClipboardManager c=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);c.setPrimaryClip(ClipData.newPlainText("Relay device details",report()));Toast.makeText(this,"Device details copied",Toast.LENGTH_SHORT).show();});
 LinearLayout scope=panel(root,"02  //  CAPABILITIES","RDC bridge",PURPLE);
 scope.addView(label("Once paired, the laptop can inspect installed apps, take requested screenshots, operate the unlocked screen, read shared fitness exports, install approved, same-signed Cataphract updates without uninstalling the app, and inspect diagnostics. Android private app data remains protected.",15,WHITE));
 LinearLayout console=panel(root,"02B  //  CONTROL","Approved operations",PURPLE);
 console.addView(label("Review laptop requests for app launch, source sync, diagnostics and workspace access. Each incoming request requires approval on this phone.",14,MUTED));
 button(console,"Open Relay control console",true,()->startActivity(new Intent(this,RelayConsoleActivity.class)));
 LinearLayout storage=panel(root,"03  //  STORAGE","Read / write workspace",GREEN);
 storage.addView(label("Exchange files through Cataphract's private workspace and a shared folder you authorise. Test both read and write operations locally.",14,MUTED));
 button(storage,"Open Relay workspace",true,()->startActivity(new Intent(this,RelayWorkspaceActivity.class)));
 LinearLayout control=panel(root,"04  //  ACCESS CONTROL","Disconnect access",GREEN);
 control.addView(label("To stop access, turn Wireless debugging OFF. To revoke the laptop permanently, open Wireless debugging > Paired devices, select the laptop and choose Forget. Closing Relay does not disconnect an already paired ADB session.",14,MUTED));
 button(control,"Open debugging controls",true,()->settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
 control.addView(label("No root. No accessibility service. No background screen recording. No remote listener or internet relay. Updates are compiled and installed through the paired RDC laptop. Pairing is controlled by Android, not this app. The laptop must be online and reachable.",13,MUTED));
 ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(root);setContentView(scroll);
 }
 @Override public void onResume(){super.onResume();if(info!=null)info.setText(report());}
}