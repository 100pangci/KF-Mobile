"""Offline receipt diagnostics. Report fixed labels only. Never print source text or field values."""
import json
import re
import sys
from html.parser import HTMLParser


class Shape(HTMLParser):
    def __init__(self):
        super().__init__()
        self.tags = []
        self.refresh = []
        self.links = []
        self.text = []
        self.hidden = False
        self.extra = False

    def handle_starttag(self, tag, attrs):
        data = dict(attrs)
        self.hidden |= bool({'hidden', 'class', 'onclick'} & data.keys()) or data.get('aria-hidden') == 'true'
        self.hidden |= bool(re.search(r'display|visibility|opacity', data.get('style') or '', re.I))
        self.extra |= len(data) != len(attrs)
        if tag == 'meta' and (data.get('http-equiv') or '').lower() == 'refresh':
            self.refresh.append(data.get('content') or '')
        if tag == 'a':
            self.links.append(data.get('href'))
        self.tags.append(tag)

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)

    def handle_endtag(self, tag):
        self.tags.append('/' + tag)

    def handle_data(self, data):
        if data.strip():
            self.text.append(data.strip())


def inspect(raw):
    try:
        html = raw.decode('utf-8', errors='strict')
    except UnicodeDecodeError:
        return {'encoding': 'invalid'}
    if '\ufffd' in html:
        return {'encoding': 'replacement'}
    page = Shape()
    page.feed(html)
    page.close()
    tags = [tag for tag in page.tags if tag not in ('html', '/html')]
    shape = 'other'
    if tags == 'head meta /head body center div br span /span br a /a /div /center /body'.split():
        shape = 'notice'
    elif tags == ['br'] and page.text == ['装备完毕', '请刷新']:
        shape = 'equip-fragment'
    elif len(page.text) == 1 and re.fullmatch(r'[0-9]+', page.text[0]):
        shape = 'counter'
    destination = 'unknown'
    for path, label in [('kf_growup.php', 'growth'), ('message.php?action=receivebox', 'inbox'),
                        ('profile.php?action=favor', 'favorites'), ('hack.php?H_name=bank', 'bank'),
                        ('kf_fw_ig_halo.php', 'aura'), ('kf_fw_ig_index.php', 'game')]:
        if len(page.refresh) == 1 and page.links == [path] and re.fullmatch(r'\d{1,3};url=' + re.escape(path), page.refresh[0]):
            destination = label
    # Whole messages only. Unknown prefixes, suffixes and long responses are never cropped into positives.
    clause = 'unknown'
    if shape == 'notice' and len(page.text) == 3 and page.text[0] == '提示信息' and page.text[2] == '如果您的浏览器没有自动跳转,请点击这里':
        clause = {'领取成功，请明天再来': 'claim-full', '操作完成': 'generic', '帖子收藏成功': 'favorite-full',
                  '已领取': 'already-claimed', '权限不足': 'denied'}.get(page.text[1], 'unknown')
    return dict(encoding='utf-8', shape=shape, destination=destination, clause=clause,
                blocked=page.hidden or page.extra, extra_markup=bool(set(tags) & {'script', 'iframe', 'form', 'style'}))


if __name__ == '__main__':
    print(json.dumps(inspect(sys.stdin.buffer.read())))
