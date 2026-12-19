package com.velo.browser;

/**
 * 1.3.4: on a page without encryption (http://), a red warning appears right under a password or card field
 * the moment it gets the focus. Everything stays inside the page: nothing typed is read or sent anywhere.
 */
final class VeloInsecureField {

    private VeloInsecureField() {
    }

    /** Pages on this phone itself never cross a network. */
    static boolean applies(String url) {
        if (url == null || !url.regionMatches(true, 0, "http://", 0, 7)) {
            return false;
        }
        String h = UrlClassifier.extractHost(url);
        return h != null && !h.equals("localhost") && !h.startsWith("127.") && !h.equals("[::1]");
    }

    // ponytail: main frame only (evaluateJavascript cannot reach a cross-origin iframe); a document-start
    // script would cover frames.
    static final String JS = "(function(){try{if(window.__veloInsec||location.protocol!=='http:')return;window.__veloInsec=1;"
            + "var box=null,cur=null;"
            + "function kind(t){if(!t||t.tagName!=='INPUT')return 0;var ty=(t.type||'').toLowerCase();"
            + "if(ty==='password')t.__veloPw=1;if(t.__veloPw)return 1;"
            + "if(/^(hidden|checkbox|radio|submit|button|file|range|color|image|reset|search|email)$/.test(ty))return 0;"
            + "var ac=(t.getAttribute('autocomplete')||'').toLowerCase();if(/(^|\\s)cc-(number|csc|exp)/.test(ac))return 2;"
            + "var s=((t.name||'')+' '+(t.id||'')+' '+(t.placeholder||'')+' '+(t.getAttribute('aria-label')||'')).toLowerCase();"
            + "return /card[\\s_-]?(number|num|no)\\b|cc[\\s_-]?(number|num)|cardnumber|credit[\\s_-]?card|\\b(cvv|cvc)2?\\b|s\\u1ed1 th\\u1ebb|so[\\s_-]?the\\b/.test(s)?2:0;}"
            + "function hide(){if(box&&box.parentNode)box.parentNode.removeChild(box);box=null;cur=null;}"
            + "function place(){if(!box||!cur)return;if(!cur.isConnected){hide();return;}var r=cur.getBoundingClientRect();"
            + "var w=Math.max(220,Math.min(r.width,360)),vw=document.documentElement.clientWidth||innerWidth;"
            + "var x=Math.max(8,Math.min(r.left,vw-w-8));box.style.width=w+'px';"
            + "box.style.left=(x+pageXOffset)+'px';box.style.top=(r.bottom+pageYOffset+6)+'px';"
            + "var b=box.getBoundingClientRect(),dx=x-b.left,dy=r.bottom+6-b.top;"
            + "if(dx||dy){box.style.left=(x+pageXOffset+dx)+'px';box.style.top=(r.bottom+pageYOffset+6+dy)+'px';}}"
            + "function show(t,k){hide();cur=t;box=document.createElement('div');box.setAttribute('role','alert');"
            + "box.id='__velo_insecure';var s=box.style;"
            + "var css={position:'absolute',zIndex:'2147483647',boxSizing:'border-box',padding:'10px 12px',borderRadius:'10px',"
            + "background:'#C62828',color:'#fff',font:'600 14px/1.4 sans-serif',textAlign:'left',margin:'0',pointerEvents:'none',"
            + "boxShadow:'0 4px 14px rgba(0,0,0,.35)'};for(var p in css)s[p]=css[p];"
            + "box.textContent=(k===1?'Kh\\u00f4ng an to\\u00e0n: \\u0111\\u1eebng nh\\u1eadp m\\u1eadt kh\\u1ea9u \\u1edf \\u0111\\u00e2y.'"
            + ":'Kh\\u00f4ng an to\\u00e0n: \\u0111\\u1eebng nh\\u1eadp s\\u1ed1 th\\u1ebb \\u1edf \\u0111\\u00e2y.')"
            + "+' Trang n\\u00e0y kh\\u00f4ng m\\u00e3 ho\\u00e1 (http), ng\\u01b0\\u1eddi kh\\u00e1c tr\\u00ean \\u0111\\u01b0\\u1eddng truy\\u1ec1n c\\u00f3 th\\u1ec3 \\u0111\\u1ecdc \\u0111\\u01b0\\u1ee3c.';"
            + "(document.body||document.documentElement).appendChild(box);place();}"
            + "function chk(t){var k=kind(t);if(k){if(t!==cur)show(t,k);else place();}else hide();}"
            + "addEventListener('focusin',function(e){chk(e.target);},true);"
            + "addEventListener('focusout',function(){setTimeout(function(){if(document.activeElement!==cur)hide();},0);},true);"
            + "addEventListener('resize',place,true);addEventListener('scroll',place,true);"
            + "chk(document.activeElement);}catch(e){}})()";
}
