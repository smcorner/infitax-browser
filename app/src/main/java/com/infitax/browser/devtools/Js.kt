package com.infitax.browser.devtools

import org.json.JSONObject

/** JavaScript snippets run inside the page. No dollar signs are used so Kotlin raw strings stay safe. */
object Js {
    val RENDERED = """(function(){return '<!DOCTYPE html>\n'+document.documentElement.outerHTML;})()"""

    val PERF = """(function(){
var r=performance.getEntriesByType('resource').map(function(e){return {n:e.name,t:e.initiatorType,d:Math.round(e.duration),s:e.transferSize||0,b:e.encodedBodySize||0,st:e.responseStatus||0};});
var n=performance.getEntriesByType('navigation').map(function(e){return {n:e.name,t:'document',d:Math.round(e.duration),s:e.transferSize||0,b:e.encodedBodySize||0,st:e.responseStatus||0};});
return JSON.stringify(n.concat(r));})()"""

    val PAGE_INFO = """(function(){
var nav=performance.getEntriesByType('navigation')[0]||{};
function cnt(s){return document.querySelectorAll(s).length;}
var vp=document.querySelector('meta[name=viewport]');
return JSON.stringify({
url:location.href,title:document.title,charset:document.characterSet,contentType:document.contentType,
doctype:document.doctype?document.doctype.name:'none',lang:document.documentElement.lang||'',
referrer:document.referrer,readyState:document.readyState,viewport:vp?vp.content:'',
counts:{elements:document.getElementsByTagName('*').length,scripts:cnt('script'),stylesheets:cnt('link[rel~=stylesheet],style'),images:cnt('img'),links:cnt('a[href]'),forms:cnt('form'),iframes:cnt('iframe')},
timingMs:{dns:Math.round((nav.domainLookupEnd-nav.domainLookupStart)||0),connect:Math.round((nav.connectEnd-nav.connectStart)||0),ttfb:Math.round((nav.responseStart-nav.requestStart)||0),domContentLoaded:Math.round(nav.domContentLoadedEventEnd||0),load:Math.round(nav.loadEventEnd||0)},
transferSize:nav.transferSize||0,
viewportSize:innerWidth+'x'+innerHeight+' @'+devicePixelRatio+'x',
userAgent:navigator.userAgent,online:navigator.onLine,cookieEnabled:navigator.cookieEnabled});})()"""

    val STORAGE = """(function(){
function dump(s){var o={};for(var i=0;i<s.length;i++){var k=s.key(i);o[k]=String(s.getItem(k)).slice(0,2000);}return o;}
function safe(n){try{return dump(window[n]);}catch(e){return {'(error)':String(e)};}}
return JSON.stringify({localStorage:safe('localStorage'),sessionStorage:safe('sessionStorage')});})()"""

    val SCHEMA = """(function(){
var out={url:location.href,title:document.title,canonical:'',jsonld:[],microdata:[],openGraph:{},twitter:{},meta:{},alternates:[]};
var c=document.querySelector('link[rel=canonical]');if(c)out.canonical=c.href;
document.querySelectorAll('link[rel=alternate][hreflang]').forEach(function(l){out.alternates.push({hreflang:l.hreflang,href:l.href});});
document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s){try{out.jsonld.push(JSON.parse(s.textContent));}catch(e){out.jsonld.push({parseError:String(e),raw:s.textContent.slice(0,2000)});}});
function md(el){var o={};var t=el.getAttribute('itemtype');if(t)o['@type']=t;
el.querySelectorAll('[itemprop]').forEach(function(p){
var sc=p.parentElement?p.parentElement.closest('[itemscope]'):null;if(sc!==el)return;
var k=p.getAttribute('itemprop');var v;
if(p.hasAttribute('itemscope'))v=md(p);else v=p.getAttribute('content')||p.getAttribute('href')||p.getAttribute('src')||p.getAttribute('datetime')||(p.textContent||'').trim();
if(o[k]===undefined)o[k]=v;else if(Array.isArray(o[k]))o[k].push(v);else o[k]=[o[k],v];});
return o;}
document.querySelectorAll('[itemscope]').forEach(function(el){var p=el.parentElement?el.parentElement.closest('[itemscope]'):null;if(!p)out.microdata.push(md(el));});
document.querySelectorAll('meta').forEach(function(m){
var k=m.getAttribute('property')||m.getAttribute('name');var v=m.getAttribute('content');if(!k||v===null)return;
if(k.indexOf('og:')===0)out.openGraph[k]=v;else if(k.indexOf('twitter:')===0)out.twitter[k]=v;else out.meta[k]=v;});
return JSON.stringify(out);})()"""

    val LINKS = """JSON.stringify(Array.from(document.querySelectorAll('a[href]')).map(function(a){return {text:(a.innerText||'').trim().slice(0,150),href:a.href,rel:a.rel||''};}))"""

    val IMAGES = """JSON.stringify(Array.from(document.images).map(function(i){return {src:i.currentSrc||i.src,alt:i.alt,width:i.naturalWidth,height:i.naturalHeight};}).concat(Array.from(document.querySelectorAll('source[srcset]')).map(function(s){return {src:s.srcset.split(',')[0].trim().split(' ')[0],alt:'',width:0,height:0};})))"""

    val HEADINGS = """JSON.stringify(Array.from(document.querySelectorAll('h1,h2,h3,h4,h5,h6')).map(function(h){return {level:h.tagName.toLowerCase(),text:(h.innerText||'').trim()};}))"""

    val TEXT = """(function(){return (document.body?document.body.innerText:'')||'';})()"""

    val TABLES = """JSON.stringify(Array.from(document.querySelectorAll('table')).map(function(t){return Array.from(t.rows).map(function(r){return Array.from(r.cells).map(function(c){return (c.innerText||'').trim();});});}))"""

    val META = """JSON.stringify(Array.from(document.querySelectorAll('meta')).map(function(m){return {name:m.getAttribute('name')||m.getAttribute('property')||m.getAttribute('http-equiv')||m.getAttribute('charset')||'',content:m.getAttribute('content')||''};}))"""

    val CONTACTS = """JSON.stringify(Array.from(document.querySelectorAll('a[href^="mailto:"],a[href^="tel:"]')).map(function(a){var h=a.getAttribute('href');return {type:h.indexOf('mailto:')===0?'email':'phone',value:h.replace(/^(mailto:|tel:)/,''),text:(a.innerText||'').trim()};}))"""

    val RESOURCES = """JSON.stringify({scripts:Array.from(document.scripts).map(function(s){return s.src||('(inline, '+s.textContent.length+' chars)');}),stylesheets:Array.from(document.querySelectorAll('link[rel~=stylesheet]')).map(function(l){return l.href;}),inlineStyles:document.querySelectorAll('style').length})"""

    val INSPECT_START = """(function(){
if(window.__ixInspect){try{window.__ixInspect.stop();}catch(e){}}
window.__ixSel=null;
var box=document.createElement('div');
box.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #38BDF8;background:rgba(56,189,248,.2);display:none';
document.documentElement.appendChild(box);
function sel(el){if(el.id)return '#'+CSS.escape(el.id);var parts=[];
while(el&&el.nodeType===1&&el!==document.body){var p=el.tagName.toLowerCase();
if(el.classList.length)p+='.'+Array.from(el.classList).slice(0,2).map(function(c){return CSS.escape(c);}).join('.');
var sib=el.parentElement?Array.from(el.parentElement.children).filter(function(x){return x.tagName===el.tagName;}):[];
if(sib.length>1)p+=':nth-of-type('+(sib.indexOf(el)+1)+')';
parts.unshift(p);el=el.parentElement;}
return 'body > '+parts.join(' > ');}
function hl(e){var t=e.target;if(!t||t===box||!t.getBoundingClientRect)return;var r=t.getBoundingClientRect();
box.style.display='block';box.style.left=r.left+'px';box.style.top=r.top+'px';box.style.width=r.width+'px';box.style.height=r.height+'px';}
function pick(e){e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();
var t=e.target;var cs=getComputedStyle(t);
var keys=['display','position','width','height','margin','padding','color','background-color','font-size','font-family','z-index'];
var st={};keys.forEach(function(k){st[k]=cs.getPropertyValue(k);});
var r=t.getBoundingClientRect();
window.__ixSel=JSON.stringify({tag:t.tagName.toLowerCase(),id:t.id,classes:Array.from(t.classList),selector:sel(t),
size:Math.round(r.width)+'x'+Math.round(r.height)+' at '+Math.round(r.left)+','+Math.round(r.top),
attributes:Array.from(t.attributes).map(function(a){return a.name+'='+a.value.slice(0,200);}),
styles:st,text:(t.innerText||'').slice(0,300),html:t.outerHTML.slice(0,3000)});
stop();}
function stop(){document.removeEventListener('touchstart',hl,true);document.removeEventListener('mouseover',hl,true);document.removeEventListener('click',pick,true);if(box.parentNode)box.parentNode.removeChild(box);window.__ixInspect=null;}
document.addEventListener('touchstart',hl,true);document.addEventListener('mouseover',hl,true);document.addEventListener('click',pick,true);
window.__ixInspect={stop:stop};return 'on';})()"""

    val INSPECT_POLL = """(function(){var s=window.__ixSel;window.__ixSel=null;return s||'';})()"""

    val INSPECT_STOP = """(function(){if(window.__ixInspect){window.__ixInspect.stop();}return 'off';})()"""

    val ERUDA = """(function(){
if(window.eruda){eruda.show();return 'shown';}
var s=document.createElement('script');s.src='https://cdn.jsdelivr.net/npm/eruda@3';
s.onload=function(){eruda.init();eruda.show();};
document.head.appendChild(s);return 'loading';})()"""

    fun evalWrapper(code: String): String =
        "(function(){try{var r=(0,eval)(" + JSONObject.quote(code) + ");" +
            "if(typeof r==='undefined')return 'undefined';if(r===null)return 'null';" +
            "if(typeof r==='object'||typeof r==='function'){try{return JSON.stringify(r,null,2)||String(r);}catch(e){return String(r);}}" +
            "return String(r);}catch(e){return 'Error: '+e;}})()"

    fun selectorQuery(selector: String, attr: String): String =
        "(function(){try{var sel=" + JSONObject.quote(selector) + ",at=" + JSONObject.quote(attr) + ";" +
            "return JSON.stringify(Array.from(document.querySelectorAll(sel)).map(function(e){" +
            "if(at==='text')return (e.innerText||e.textContent||'').trim();" +
            "if(at==='html')return e.outerHTML;" +
            "return e.getAttribute(at)||e[at]||'';}));}catch(e){return JSON.stringify({error:String(e)});}})()"
}
