const fs=require('node:fs'), path=require('node:path');
const root=path.resolve(__dirname,'..');
const read=p=>fs.readFileSync(path.join(root,p),'utf8');
const output=`// Generated; see NOTICE and vendor/LICENSE.
var __spotify=(function(){
var provider; function registerExtension(v){provider=v;}
${read('vendor/spotify-web/index.js')}
return provider;
})();
var __youtube=(function(){
var provider; function registerExtension(v){provider=v;}
${read('vendor/youtube-music/index.js')}
return {provider:provider,search:function(q){return performSearchSync(q,YT_SEARCH_PARAMS.tracks);},directDownload:function(video,output,cover){
var page=getYouTubePageInfo(video);
return tryInnerTubeDownloadsLazily(video,page,output,'https://music.youtube.com/watch?v='+video,cover) || {success:false,error_type:'direct_audio_unavailable',error_message:'YouTube requiere verificación o no entregó audio directo utilizable'};
}};
})();
${read('src/adapter.js')}`;
fs.writeFileSync(path.join(root,'extension/index.js'),output);
const manifest=JSON.parse(read('vendor/spotify-web/manifest.json'));
Object.assign(manifest,{name:'rmusic-spotify-youtube',displayName:'RMusic · Spotify Web + YouTube Music',version:'0.2.0',description:'Spotify Web para catálogo y YouTube Music para audio directo.',type:['metadata_provider','download_provider'],homepage:'https://github.com/jemmdlher-boop/RMusic'});
manifest.permissions.network.push('music.youtube.com','*.youtube.com','i.ytimg.com','*.googlevideo.com');
manifest.permissions.file=true;
manifest.settings=[{key:'manualGvsPoToken',label:'PO token YouTube opcional',type:'string',secret:true,default:''},{key:'logLevel',label:'Nivel de registro',type:'select',default:'warn',options:['error','warn','info','debug']}];
manifest.qualityOptions=[{id:'best',label:'Mejor audio directo disponible'}];
fs.writeFileSync(path.join(root,'extension/manifest.json'),JSON.stringify(manifest,null,2)+'\n');
