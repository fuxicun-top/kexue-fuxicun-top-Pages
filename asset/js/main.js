/*
	HTML Starter Template - Main JavaScript
	Original Source: https://github.com/AsisYu/html-starter-qwpicu.git
	License: Open Source
	Author: AsisYu
	Description: Main JavaScript functionality for the personal homepage template
*/

var iUp = (function () {
	var t = 0,
		d = 150,
		clean = function () {
			t = 0;
		},
		up = function (e) {
			setTimeout(function () {
				$(e).addClass("up")
			}, t);
			t += d;
		},
		down = function (e) {
			$(e).removeClass("up");
		},
		toggle = function (e) {
			setTimeout(function () {
				$(e).toggleClass("up")
			}, t);
			t += d;
		};
	return {
		clean: clean,
		up: up,
		down: down,
		toggle: toggle
	}
})();
yiyan = "";

// ===== 安全转义与链接校验（主页配置/一言均为外部数据，拼页面前必须处理）=====
function escapeHtmlText(value) {
	return String(value == null ? '' : value)
		.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
		.replace(/"/g, '&quot;').replace(/'/g, '&#39;');
}
// 只允许 http/https/mailto、站内相对路径与 # 锚点，其余（如 javascript:）一律拒绝
function safeHref(value) {
	var href = String(value == null ? '' : value).trim();
	if (!href) return '';
	if (href.charAt(0) === '#') return href;
	if (/^(https?:|mailto:)/i.test(href)) return href;
	if (/^[a-z][a-z0-9+.-]*:/i.test(href)) return '';
	if (href.indexOf('//') === 0) return 'https:' + href;
	return href;
}
function safeTarget(value) {
	return (value === '_blank' || value === '_self' || value === '_parent' || value === '_top') ? value : '';
}
function safeIconClass(value) {
	var cls = String(value == null ? '' : value).trim();
	return /^[A-Za-z0-9 _-]+$/.test(cls) ? cls : '';
}
// 背景图只接受 http/https 或相对路径
function safeBgUrl(value) {
	var url = String(value == null ? '' : value).trim();
	if (!url || /["'()\\\s]/.test(url)) return '';
	if (/^https?:\/\//i.test(url)) return url;
	if (/^[a-z][a-z0-9+.-]*:/i.test(url) || url.indexOf('//') === 0) return '';
	return url;
}
// 后台「默认一言文案」是管理员自填 HTML：保留排版标签，剥离脚本类危险内容
function sanitizeDefaultDescription(html) {
	var tpl = document.createElement('template');
	tpl.innerHTML = String(html == null ? '' : html);
	var bad = tpl.content.querySelectorAll('script,iframe,object,embed,link,meta,form,base');
	bad.forEach(function (el) { el.remove(); });
	tpl.content.querySelectorAll('*').forEach(function (el) {
		Array.prototype.slice.call(el.attributes).forEach(function (attr) {
			var name = attr.name.toLowerCase();
			if (name.indexOf('on') === 0 || name === 'srcdoc' || name === 'formaction') el.removeAttribute(attr.name);
			if ((name === 'href' || name === 'src' || name === 'xlink:href') && !safeHref(attr.value)) el.removeAttribute(attr.name);
			if (name === 'style' && /expression|javascript:/i.test(attr.value)) el.removeAttribute(attr.name);
		});
	});
	return tpl.innerHTML;
}


// 文字高亮处理函数
function processTextWithHighlights(text) {
	// 定义需要高亮的文字和对应的样式类
	var highlightRules = [
		{ word: '明确', class: 'highlight-red' },
		{ word: '和', class: 'highlight-green' },
		{ word: '梦想', class: 'highlight-blue' },
		{ word: '希望', class: 'highlight-purple' },
		{ word: '爱', class: 'highlight-pink' },
		{ word: '美', class: 'highlight-cyan' },
		{ word: '真', class: 'highlight-yellow' },
		{ word: '善', class: 'highlight-orange' },
		{ word: '自由', class: 'highlight-red' },
		{ word: '快乐', class: 'highlight-green' },
		{ word: '幸福', class: 'highlight-blue' },
		{ word: '成功', class: 'highlight-purple' },
		{ word: '努力', class: 'highlight-pink' },
		{ word: '坚持', class: 'highlight-cyan' },
		{ word: '勇气', class: 'highlight-yellow' },
		{ word: '智慧', class: 'highlight-orange' },
		{ word: '时间', class: 'highlight-red' },
		{ word: '生命', class: 'highlight-green' },
		{ word: '青春', class: 'highlight-blue' },
		{ word: '未来', class: 'highlight-purple' },
		{ word: '过去', class: 'highlight-pink' },
		{ word: '现在', class: 'highlight-cyan' },
		{ word: '朋友', class: 'highlight-yellow' },
		{ word: '家人', class: 'highlight-orange' },
		{ word: '学习', class: 'highlight-red' },
		{ word: '成长', class: 'highlight-green' },
		{ word: '改变', class: 'highlight-blue' },
		{ word: '选择', class: 'highlight-purple' },
		{ word: '决定', class: 'highlight-pink' },
		{ word: '思考', class: 'highlight-cyan' }
	];
	
	// 随机高亮方案：根据字符长度随机选择字符进行高亮（纯文本输入，输出已转义）
	var randomHighlightedText = addRandomHighlights(String(text == null ? '' : text));
	
	return randomHighlightedText;
}

// 随机高亮函数
function addRandomHighlights(text) {
	// 输入为纯文本（未转义），逐字输出时转义，避免外部内容注入
	var cleanText = text;
	var textLength = cleanText.length;
	
	// 根据文本长度决定随机高亮的字符数量
	var highlightCount;
	if (textLength <= 10) {
		highlightCount = Math.floor(textLength * 0.3); // 30%的字符
	} else if (textLength <= 20) {
		highlightCount = Math.floor(textLength * 0.25); // 25%的字符
	} else {
		highlightCount = Math.floor(textLength * 0.2); // 20%的字符
	}
	
	// 确保至少高亮1个字符，最多不超过文本长度的一半
	highlightCount = Math.max(1, Math.min(highlightCount, Math.floor(textLength / 2)));
	
	// 生成随机索引数组
	var randomIndexes = [];
	while (randomIndexes.length < highlightCount) {
		var randomIndex = Math.floor(Math.random() * textLength);
		// 避免重复索引，并且跳过标点符号和空格
		if (randomIndexes.indexOf(randomIndex) === -1 && 
			!/[\s\p{P}]/u.test(cleanText[randomIndex])) {
			randomIndexes.push(randomIndex);
		}
	}
	
	// 对随机索引进行排序，确保从后往前替换
	randomIndexes.sort(function(a, b) { return b - a; });
	
	// 创建结果数组
	var result = cleanText.split('');
	
	// 为随机选中的字符添加高亮
	randomIndexes.forEach(function(index) {
		var char = result[index];
		// 从8种颜色中随机选择高亮
		var highlightClasses = [
			'highlight-red', 'highlight-green', 'highlight-blue', 'highlight-purple',
			'highlight-orange', 'highlight-cyan', 'highlight-pink', 'highlight-yellow'
		];
		var randomClassIndex = Math.floor(Math.random() * highlightClasses.length);
		var highlightClass = highlightClasses[randomClassIndex];
		result[index] = '<span class="' + highlightClass + '">' + escapeHtmlText(char) + '</span>';
	});
	
	return result.map(function (part) {
		return part.indexOf('<span ') === 0 ? part : escapeHtmlText(part);
	}).join('');
}

$(document).ready(function () {

	// 获取一言数据：优先一言 API，失败/超时/返回空才用后台默认文案兜底
	function showDefaultDescription(data) {
		var fallback = data && data.defaultDescription ? String(data.defaultDescription).trim() : '';
		if (fallback) $('#description').html(sanitizeDefaultDescription(fallback));
		// 默认文案也为空则保留页面硬编码文案不动
	}
	function loadHitokoto(data) {
		var hitokotoUrl = (data && data.hitokotoApi) || window._grzyHitokotoApi || 'https://v1.hitokoto.cn';
		var controller = (typeof AbortController !== 'undefined') ? new AbortController() : null;
		var timer = controller ? setTimeout(function () { controller.abort(); }, 3000) : null;
		fetch(hitokotoUrl, controller ? { signal: controller.signal } : undefined).then(function (res) {
			if (!res.ok) throw new Error('一言接口 HTTP ' + res.status);
			return res.json();
		}).then(function (e) {
			if (timer) clearTimeout(timer);
			if (!e || !e.hitokoto || !String(e.hitokoto).trim()) throw new Error('一言接口返回为空');
			yiyan = e.hitokoto;
			var processedHitokoto = processTextWithHighlights(e.hitokoto);
			var from = e.from ? "<br/> -「<strong>" + escapeHtmlText(e.from) + "</strong>」" : '';
			$('#description').html(processedHitokoto + from);
		}).catch(function (err) {
			if (timer) clearTimeout(timer);
			console.error('一言加载失败，使用后台默认文案兜底:', err);
			showDefaultDescription(data);
		});
	}
	if (_kvReady) {
	  _kvReady.then(function (data) { loadHitokoto(data || null); });
	} else {
	  loadHitokoto(null);
	}
// var url = 'https://query.yahooapis.com/v1/public/yql' + 
	// '?q=' + encodeURIComponent('select * from json where url=@url') +
	// '&url=' + encodeURIComponent('https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8') +
	// '&format=json&callback=?';

	/**
	 * 获取Bing壁纸
	 * 原先 YQL 已经无法提供服务了
	 * 改用 JsonBird：https://bird.ioliu.cn/
	 * 
	 */
	// var url = '';
	// var imgUrls = JSON.parse(sessionStorage.getItem("imgUrls"));
	// var index = sessionStorage.getItem("index");
	// var $panel = $('#panel');
	// if (imgUrls == null) {
	// 	imgUrls = new Array();
	// 	index = 0;
	// 	$.get(url, function (result) {
	// 		images = result.images;
	// 		for (let i = 0; i < images.length; i++) {
	// 			const item = images[i];
	// 			imgUrls.push(item.url);
	// 		}
	// 		var imgUrl = imgUrls[index];
	// 		var url = "https://www.bing.com" + imgUrl;
	// 		$panel.css("background", "url('" + url + "') center center no-repeat #666");
	// 		$panel.css("background-size", "cover");
	// 		sessionStorage.setItem("imgUrls", JSON.stringify(imgUrls));
	// 		sessionStorage.setItem("index", index);
	// 	});
	// } else {
	// 	if (index == 7)
	// 		index = 0;
	// 	else
	// 		index++;
	// 	var imgUrl = imgUrls[index];
	// 	var url = "https://www.bing.com" + imgUrl;
	// 	$panel.css("background", "url('" + url + "') center center no-repeat #666");
	// 	$panel.css("background-size", "cover");
	// 	sessionStorage.setItem("index", index);
	// }

	$(".iUp").each(function (i, e) {
		iUp.up(e);
	});

	$(".js-avatar")[0].onload = function () {
		$(".js-avatar").addClass("show");
	}
});

$('.btn-mobile-menu__icon').click(function () {
	if ($('.navigation-wrapper').css('display') == "block") {
		$('.navigation-wrapper').on('webkitAnimationEnd mozAnimationEnd MSAnimationEnd oanimationend animationend', function () {
			$('.navigation-wrapper').toggleClass('visible animated bounceOutUp');
			$('.navigation-wrapper').off('webkitAnimationEnd mozAnimationEnd MSAnimationEnd oanimationend animationend');
		});
		$('.navigation-wrapper').toggleClass('animated bounceInDown animated bounceOutUp');

	} else {
		$('.navigation-wrapper').toggleClass('visible animated bounceInDown');
	}
	$('.btn-mobile-menu__icon').toggleClass('social iconfont icon-list social iconfont icon-ngleup animated fadeIn');
});

// 关于弹窗
$(document).on('click', 'a[href="#about"]', function(e) {
	e.preventDefault();
	var about = document.getElementById('about');
	if (about) {
		about.style.display = 'block';
		// 首次打开时加载 CHANGELOG
		if (!window._changelogLoaded && !window._changelogLoading) {
			window._changelogLoading = true;
			loadChangelogTimeline().then(function (ok) {
				window._changelogLoading = false;
				if (ok) window._changelogLoaded = true;
			});
		}
	}
});
$(document).on('click', '#about', function(e) {
	if (e.target === this) this.style.display = 'none';
});

// 加载 CHANGELOG 渲染为时间线
async function loadChangelogTimeline() {
	try {
		const res = await fetch('./CHANGELOG?_t=' + Date.now());
		if (!res.ok) throw new Error('CHANGELOG HTTP ' + res.status);
		const text = await res.text();
		const entries = parseChangelog(text);
		const container = document.getElementById('changelog-timeline');
		if (!container || !entries.length) throw new Error('CHANGELOG 内容为空');
		container.innerHTML = entries.map((entry, i) => {
			const isLast = i === entries.length - 1;
			const dotColor = entry.type === '新增' ? '#22c55e' : entry.type === '修复' ? '#ef4444' : '#faab41';
			return `
				<div style="position: relative; padding-left: 28px; padding-bottom: ${isLast ? '0' : '20px'};">
					<div style="position: absolute; left: 0; top: 4px; width: 10px; height: 10px; border-radius: 50%; background: ${dotColor}; box-shadow: 0 0 8px ${dotColor}60;"></div>
					${!isLast ? '<div style="position: absolute; left: 4px; top: 16px; width: 2px; height: calc(100% - 6px); background: rgba(255,255,255,0.1);"></div>' : ''}
					<div style="background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.08); border-radius: 12px; padding: 14px 16px; margin-bottom: 4px;">
						<div style="display: flex; align-items: center; gap: 8px; margin-bottom: 8px;">
							<span style="font-size: 13px; font-weight: 700; color: #faab41;">${escapeHtmlText(entry.version)}</span>
							<span style="font-size: 11px; color: rgba(255,255,255,0.4);">${escapeHtmlText(entry.date)}</span>
						</div>
						<ul style="list-style: none; padding: 0; margin: 0;">
							${entry.items.map(item => {
								let icon = '●';
								let color = 'rgba(255,255,255,0.6)';
								if (item.startsWith('新增')) { icon = '✦'; color = '#22c55e'; }
								else if (item.startsWith('修复')) { icon = '✎'; color = '#ef4444'; }
								else if (item.startsWith('优化')) { icon = '◆'; color = '#faab41'; }
								else if (item.startsWith('品牌')) { icon = '★'; color = '#a78bfa'; }
								else if (item.startsWith('地址')) { icon = '→'; color = '#38bdf8'; }
								return `<li style="color: ${color}; font-size: 13px; line-height: 1.5; margin-bottom: 2px;"><span style="margin-right: 4px;">${icon}</span>${escapeHtmlText(item.replace(/^[^：：]+[：:]/, ''))}</li>`;
							}).join('')}
						</ul>
					</div>
				</div>`;
		}).join('');
		return true;
	} catch (e) {
		console.error('加载更新日志失败:', e);
		const container = document.getElementById('changelog-timeline');
		if (container) container.innerHTML = '<p style="text-align: center; color: rgba(255,255,255,0.3); font-size: 13px;">更新日志加载失败，关闭后重新打开可重试。</p>';
		return false;
	}
}

function parseChangelog(text) {
	const versions = [];
	const blocks = text.split(/^## /m).filter(b => b.trim());
	blocks.forEach(block => {
		const lines = block.trim().split('\n');
		const header = lines[0].trim();
		// 解析版本号 v2.1.20260725120000
		const verMatch = header.match(/^(v[\d.]+)(\d{14})?$/);
		let version = header;
		let date = '';
		if (verMatch) {
			version = verMatch[1];
			if (verMatch[2]) {
				const ts = verMatch[2];
				date = `${ts.substring(0,4)}-${ts.substring(4,6)}-${ts.substring(6,8)} ${ts.substring(8,10)}:${ts.substring(10,12)}:${ts.substring(12,14)}`;
			}
		}
		const items = lines.slice(1).map(l => l.replace(/^- /, '').trim()).filter(Boolean);
		versions.push({ version, date, items });
	});
	return versions;
}

//title
// 从当前页面标题获取基础名称（优先使用 KV 数据，无数据时使用默认值）
var originalTitle = document.title.replace(/ - .*$/, '');

function updateTimeTitle() {
  // 获取当前时间
  var currentDateTime = new Date();
  
  // 格式化时间。以下格式为：小时
  var hour = currentDateTime.getHours();

  //两位值
  var formattedHours = hour.toString().padStart(2, '0');

  //判断
  if (formattedHours <= 5) {
    formattedText = "深夜啦，还不休息吗？身体是革命的本钱哦";
} else if (formattedHours <= 8) {
    formattedText = "早上好，昨晚睡得还好吗？";
} else if (formattedHours <= 10) {
    formattedText = "而你 我的朋友，天一亮你才是真正的帕鲁";
} else if (formattedHours >= 16 && formattedHours <= 17) {
    formattedText = "傍晚了，想好吃什么了吗？";
} else if (formattedHours >= 20 && formattedHours <= 24) {
    formattedText = "快深夜了，再忙也要注意休息呀";
} else {
    formattedText = yiyan;
}

  // 仅在原始标题基础上添加当前时间信息
  document.title = originalTitle + " - " + formattedText;
}

// 定期更新标题以保持时间更新
setInterval(updateTimeTitle, 1000);

// ==================== KV 首页配置加载 ====================
// 从 admin/grzy.json 获取 KV 数据，有数据则替换页面硬编码的默认值
var _kvReady = null;
(function loadGrzyFromKV() {
  _kvReady = fetch('./admin/grzy.json')
    .then(function (res) { return res.json(); })
    .then(function (data) {
      if (!data || typeof data !== 'object') return;

      // 1. 页面标题
      if (data.pageTitle) document.title = data.pageTitle;

      // 2. SEO meta
      var kw = document.querySelector("meta[name='keywords']");
      if (kw && data.keywords) kw.setAttribute('content', data.keywords);
      var desc = document.querySelector("meta[name='description']");
      if (desc && data.description) desc.setAttribute('content', data.description);

      // 3. 头像
      var avatarEls = document.querySelectorAll('[data-grzy="avatarUrl"]');
      avatarEls.forEach(function (el) { var u = safeBgUrl(data.avatarUrl); if (u) el.src = u; });
      var fallbackEls = document.querySelectorAll('[data-grzy="avatarFallback"]');
      fallbackEls.forEach(function (el) { var u = safeBgUrl(data.avatarFallback); if (u) el.src = u; });

      // 10. 首页背景图
      if (data.bgImageUrl) {
        var bgEl = document.getElementById('bg');
        var safeBg = safeBgUrl(data.bgImageUrl);
        if (bgEl && safeBg) bgEl.style.backgroundImage = 'url("' + safeBg + '")';
      }

      // 4. 昵称 & 签名
      var nameEl = document.querySelector('[data-grzy="name"]');
      if (nameEl && data.name) nameEl.textContent = data.name;
      var subtitleEl = document.querySelector('[data-grzy="subtitle"]');
      if (subtitleEl && data.subtitle) subtitleEl.textContent = data.subtitle;

      // 5. 导航按钮（KV 数据缺失时保留页面硬编码的默认值；DOM API 构建防注入）
      if (data.navButtons && Array.isArray(data.navButtons) && data.navButtons.length > 0) {
        var navContainer = document.getElementById('grzy-navButtons');
        if (navContainer) {
          var navFrag = document.createDocumentFragment();
          data.navButtons.forEach(function (btn) {
            var href = btn && safeHref(btn.href);
            if (!href || !btn.text) return;
            var a = document.createElement('a');
            a.href = href;
            a.className = 'pill-button';
            var target = safeTarget(btn.target);
            if (target) a.target = target;
            if (target === '_blank') a.rel = 'noopener';
            ['pill-left', 'pill-right'].forEach(function (cls) {
              var decor = document.createElement('div');
              decor.className = 'pill-button-decor ' + cls;
              a.appendChild(decor);
            });
            var span = document.createElement('span');
            span.className = 'pill-button-text';
            span.textContent = btn.text;
            a.appendChild(span);
            navFrag.appendChild(a);
          });
          if (navFrag.childNodes.length) {
            navContainer.textContent = '';
            navContainer.appendChild(navFrag);
          }
        }
      }

      // 6. 社交链接（KV 数据缺失时保留页面硬编码的默认值；DOM API 构建防注入）
      if (data.socialLinks && Array.isArray(data.socialLinks) && data.socialLinks.length > 0) {
        var socialContainer = document.getElementById('grzy-socialLinks');
        if (socialContainer) {
          var socialFrag = document.createDocumentFragment();
          data.socialLinks.forEach(function (link) {
            var href = link && safeHref(link.href);
            var iconClass = link && safeIconClass(link.icon);
            if (!href || !iconClass) return;
            if (!/^(fas|fab|far|fal)\s/.test(iconClass)) {
              var brandIcons = ['github', 'twitter', 'linkedin', 'instagram', 'youtube', 'tiktok', 'telegram', 'discord', 'wechat', 'qq', 'weibo', 'bilibili'];
              var isBrand = brandIcons.some(function (b) { return iconClass.indexOf(b) !== -1 || (link.title && String(link.title).indexOf(b) !== -1); });
              iconClass = (isBrand ? 'fab ' : 'fas ') + iconClass;
            }
            var a = document.createElement('a');
            a.href = href;
            a.className = 'contact-icon';
            var target = safeTarget(link.target);
            if (target) a.target = target;
            if (target === '_blank') a.rel = 'noopener';
            if (link.title) a.title = link.title;
            var icon = document.createElement('i');
            icon.className = iconClass;
            a.appendChild(icon);
            socialFrag.appendChild(a);
          });
          if (socialFrag.childNodes.length) {
            socialContainer.textContent = '';
            socialContainer.appendChild(socialFrag);
          }
        }
      }

      // 7. 一言 API 地址（后续一言请求会用）
      if (data.hitokotoApi) window._grzyHitokotoApi = data.hitokotoApi;

      // 8. 版权名称
      var copyrightEl = document.querySelector('[data-grzy="copyrightName"]');
      if (copyrightEl) copyrightEl.textContent = data.copyrightName || copyrightEl.textContent;

      // 9. 备案号
      var beianEl = document.querySelector('[data-grzy="beianText"]');
      if (beianEl) beianEl.textContent = data.beianText || beianEl.textContent;
      var beianLink = beianEl ? beianEl.closest('a') : null;
      if (data.beianUrl && beianLink && safeHref(data.beianUrl)) beianLink.href = safeHref(data.beianUrl);

      // 更新 originalTitle 以便动态标题使用
      if (data.pageTitle) {
        originalTitle = data.pageTitle;
      }

      return data;
    })
    .catch(function () {
      // KV 不可用或无数据，保持页面硬编码的默认值不动
    });
})();
