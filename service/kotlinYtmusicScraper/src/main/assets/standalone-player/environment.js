// Host APIs for the isolated guest playback VM. Timers run only during active extraction.
var globalThis = this;
var window = this, self = this, top = this, parent = this;
var location = {href:'https://www.youtube.com/',origin:'https://www.youtube.com',protocol:'https:',hostname:'www.youtube.com',host:'www.youtube.com',pathname:'/',search:'',hash:''};
var origin = location.origin;
var navigator = {userAgent:'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3',language:'en-US',languages:['en-US','en'],platform:'Win32',hardwareConcurrency:4,maxTouchPoints:0,cookieEnabled:true,onLine:true};
var performance = {now:function(){return __clock();},timeOrigin:Date.now()-__clock(),timing:{},getEntriesByType:function(){return [];}};
var console = {log:function(){},warn:function(){},error:function(){},debug:function(){}};
var screen = {width:1920,height:1080,availWidth:1920,availHeight:1040,colorDepth:24,pixelDepth:24};
var innerWidth=1920,innerHeight=1080,outerWidth=1920,outerHeight=1080,devicePixelRatio=1;
function EventTarget() {}
EventTarget.prototype.addEventListener=function(){};
EventTarget.prototype.removeEventListener=function(){};
EventTarget.prototype.dispatchEvent=function(){return true;};
function Node(){this.childNodes=[];this.children=[];this.parentNode=null;}
Node.prototype=Object.create(EventTarget.prototype);
Node.prototype.appendChild=function(n){n.parentNode=this;this.childNodes.push(n);this.children.push(n);return n;};
Node.prototype.removeChild=function(n){this.childNodes=this.childNodes.filter(function(x){return x!==n;});return n;};
Node.prototype.cloneNode=function(){return new this.constructor();};
function Element(name){Node.call(this);this.tagName=(name||'div').toUpperCase();this.nodeName=this.tagName;this.nodeType=1;this.style={};this.attributes=[];this.textContent='';this.innerHTML='';this.classList={add:function(){},remove:function(){},contains:function(){return false;}};}
Element.prototype=Object.create(Node.prototype);Element.prototype.constructor=Element;
Element.prototype.getBoundingClientRect=function(){return {x:0,y:0,width:0,height:0,top:0,left:0,right:0,bottom:0};};
Element.prototype.setAttribute=function(k,v){this[k]=String(v);};
Element.prototype.getAttribute=function(k){return this[k]||null;};
Element.prototype.getElementsByTagName=function(){return [];};
Element.prototype.querySelectorAll=function(){return [];};
Element.prototype.querySelector=function(){return null;};
var HTMLElement=Element,HTMLDivElement=Element,HTMLCanvasElement=Element,HTMLIFrameElement=Element;
function Document(){Node.call(this);this.nodeType=9;this.documentElement=new Element('html');this.head=new Element('head');this.body=new Element('body');this.documentElement.appendChild(this.head);this.documentElement.appendChild(this.body);this.referrer='https://www.youtube.com/';this.URL=location.href;this.cookie='';this.hidden=false;this.visibilityState='visible';this.readyState='complete';this.defaultView=window;this.compatMode='CSS1Compat';this.characterSet='UTF-8';this.title='';}
Document.prototype=Object.create(Node.prototype);Document.prototype.constructor=Document;
Document.prototype.createElement=function(n){return new Element(n);};
Document.prototype.createElementNS=function(ns,n){return new Element(n);};
Document.prototype.createTextNode=function(t){return {nodeType:3,textContent:String(t)};};
Document.prototype.getElementById=function(){return null;};
Document.prototype.getElementsByTagName=function(n){return n==='head'?[this.head]:n==='body'?[this.body]:[];};
Document.prototype.querySelector=function(){return null;};
Document.prototype.querySelectorAll=function(){return [];};
var document=new Document();
function getComputedStyle(){return {getPropertyValue:function(){return '';}};}
function addEventListener(){} function removeEventListener(){}
function Storage(){this.length=0;}
Storage.prototype.getItem=function(k){return Object.prototype.hasOwnProperty.call(this,k)?String(this[k]):null;};
Storage.prototype.setItem=function(k,v){this[k]=String(v);};
Storage.prototype.removeItem=function(k){delete this[k];};
Storage.prototype.clear=function(){};
var localStorage=new Storage(),sessionStorage=new Storage();
var atob=function(v){return __atob(v);},btoa=function(v){return __btoa(v);};
var __timers={},__timerId=0;
function setTimeout(fn,ms){var id=++__timerId;__timers[id]={fn:fn,at:__clock()+(+ms||0),repeat:0};return id;}
function clearTimeout(id){delete __timers[id];}
function setInterval(fn,ms){var id=++__timerId;__timers[id]={fn:fn,at:__clock()+(+ms||1),repeat:+ms||1};return id;}
var clearInterval=clearTimeout;
function requestAnimationFrame(fn){return setTimeout(function(){fn(__clock());},16);}
var cancelAnimationFrame=clearTimeout;
function __pump(){var now=__clock();Object.keys(__timers).forEach(function(id){var t=__timers[id];if(t&&t.at<=now){if(t.repeat)t.at=now+t.repeat;else delete __timers[id];t.fn();}});}
var isSecureContext=true;
var crypto={getRandomValues:function(array){
    if(!ArrayBuffer.isView(array)||array instanceof Float32Array||array instanceof Float64Array||array instanceof DataView||array.byteLength>65536)throw new TypeError('Invalid random buffer');
    var bytes=new Uint8Array(array.buffer,array.byteOffset,array.byteLength),random=__random(bytes.length);
    for(var i=0;i<bytes.length;i++)bytes[i]=random.charCodeAt(i);
    return array;
}};
