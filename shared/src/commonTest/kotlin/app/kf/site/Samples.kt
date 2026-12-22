package app.kf.site

// Reduced site fragments. All content, identifiers and destinations are replacements.
internal object Samples {
    const val Login = """
<form action="login.php?" method="post" name="login">
<input name="forward" type="hidden"/>
<input name="jumpurl" type="hidden"/>
<input name="step" type="hidden" value="2"/>
<input name="lgt" type="hidden"/>
<input name="hideid" type="hidden"/>
<input name="cktime" type="hidden"/>
<tr>
<td>
<input name="pwuser" type="text"/>
</td>
<td>
</td>
</tr>
<tr>
<td>
<input name="pwpwd" type="password"/>
</td>
<td>
</td>
</tr>
<tr>
<td>
<input name="submit" type="submit" value="登录"/>
</td>
<td>
</td>
</tr>
<tr>
<td>
</td>
<td>
</td>
</tr>
<tr>
<td>
<a class="k_butt k_blk k_anbig">
</a>
</td>
<td>
</td>
</tr>
<tr>
<td>
<hr/>
<hr/>
</td>
</tr>
</form>
"""
    const val Home = """
<li class="topmenuo3">
<a>讨论</a>
<ul class="topmenuo2">
<li>
<a href="thread.php?fid=1">示例版</a>
</li>
</ul>
</li>
<div class="indexlbtc">
<a href="read.php?tid=2&amp;sf=abc" title="《示例主题》" uname="示例作者">
<span class="indexlbtc_t">
<span class="indexlbtc_l">讨论</span>
<span class="indexlbtc_h">2</span>示例主题</span>
<span class="indexlbtc_s">刚刚</span>
</a>
</div>
<div class="rightboxa">
<span class="k_f18">最新主题帖</span>
<a href="read.php?tid=3&amp;sf=def">
<span class="righttita">新主题</span>
<span class="k_fr k_fch">
</span>
</a>
</div>
"""
    const val Listing = """
<table class="k_thlist">
<tr>
<td>
<div class="k_tt_box">
<a>
<font>分类</font>
</a>
<a class="k_tt" href="read.php?tid=2&amp;sf=abc">示例主题</a>
</div>
</td>
<td>
<ul>
<li>
<a>15</a>
</li>
<li>
<div class="k_tt_marks">
<span class="k_statusmark">顶</span>
</div>
</li>
</ul>
</td>
<td>
<a class="bl">示例作者</a>
<div class="k_td_pdate">2026-01-01</div>
</td>
<td>昨天</td>
</tr>
</table>
<ul class="pages">
<li>
<a href="thread.php?fid=1&amp;page=2">下一页</a>
</li>
</ul>
"""
    const val Reading = """
<h1 class="k_head_title">示例主题</h1>
<div class="readtext k_flr k_flr--op" id="pidtpc">
<div class="k_flr_rail">
<div class="k_flr_no" data-no="0">
</div>
<a class="k_flr_name">示例作者</a>
</div>
<div class="k_flr_main">
<div class="k_flr_head">
<span class="k_flr_time">2026-01-01 12:00</span>
</div>
<div class="k_flr_body">
<fieldset>
<legend>Quote:</legend>引用示例</fieldset>第一行<br/>第二行<img src="000/post/sample.gif"/>
<a href="https://example.org/">参考</a>
</div>
</div>
</div>
<ul class="pages">
<li>
<a href="read.php?tid=2&amp;sf=abc&amp;fpage=0&amp;page=2">下一页</a>
</li>
</ul>
"""
}
