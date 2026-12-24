"""Offline inspection of a local response. No network client, field values or body text in output."""
import json
import re
import sys
from pathlib import Path
from urllib.parse import urljoin, urlsplit, parse_qs

from bs4 import BeautifulSoup

ROOT = 'https://bbs.99gal.com/'
PATHS = {'login.php', 'index.php', 'search.php', 'read.php', 'thread.php', 'profile.php',
         'message.php', 'post.php', 'job.php', 'hack.php', 'kf_tidfavor.php'}
FIELDS = set('pwuser pwpwd step keyword method sch_area s_type f_fid orderway asc submit action '
             'authorid page searchid sid seekfid tid fid sf spid pid verify atc_content atc_title msg_title '
             'ifsave delid[] attachment_ article p_type job type'.split())


def path_shape(raw):
    url = urlsplit(urljoin(ROOT, raw))
    if url.scheme != 'https' or url.netloc != urlsplit(ROOT).netloc or url.path[1:] not in PATHS:
        return 'other'
    names = sorted(FIELDS.intersection(parse_qs(url.query, keep_blank_values=True)))
    return url.path + ('?' + '&'.join(names) if names else '')


def structure(doc):
    forms = []
    for form in doc.select('form[action]'):
        name = path_shape(form['action'])
        if name == 'other':
            continue
        forms.append([name, 'POST' if form.get('method', '').lower() == 'post' else 'GET',
                      sorted(FIELDS.intersection(i['name'] for i in form.select('[name]')))])
    boxes = doc.select('.k_msgbox_txt, .k_bank_tip, .k_thhead_search, .ped_notice')
    notices = ' '.join(b.get_text(strip=True) for b in boxes)
    categories = ['权限', '已过期', '请登录', '频繁', '秒后', '余额不足', '验证码', '成功', '失败',
                  '扣除', '免费', '消耗', 'KFB', '积分', '未找到', '没有符合', '购买后可见', '审核']
    counts = {s: len(doc.select(s)) for s in ['form[name=login]', '.topmenuo', '.indexlbtc',
              '.k_thlist .k_tt', 'table.thread1 tr', '.k_flr', '.k_msg_tbl tr', '.k_fav_r', '.k_msgbox_txt', '.k_bank']}
    return dict(counts=counts, forms=forms, signals=[c for c in categories if c in notices],
                links=sorted({path_shape(a['href']) for a in doc.select('.pages a[href], .k_msgbox a[href]')}),
                refresh=bool(doc.select('meta[http-equiv=refresh i]')))


def compare(*pages):
    previous = {}
    for doc in pages:
        current = structure(doc)
        print(json.dumps({k: v for k, v in current.items() if previous.get(k) != v}, ensure_ascii=False))
        previous = current


if __name__ == '__main__':
    compare(*(BeautifulSoup(Path(path).read_bytes(), 'html.parser') for path in sys.argv[1:]))
