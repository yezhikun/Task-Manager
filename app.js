const express = require('express');
const cors = require('cors');
const fs = require('fs');
const path = require('path');
const https = require('https');

const app = express();
const PORT = process.env.PORT || 9090;
const DATA_DIR = path.join(__dirname, 'data');
const TASKS_FILE = path.join(DATA_DIR, 'tasks.json');
const CONFIG_FILE = path.join(DATA_DIR, 'config.json');

// 确保数据目录存在
if (!fs.existsSync(DATA_DIR)) {
    fs.mkdirSync(DATA_DIR, { recursive: true });
}

// 确保 tasks.json 存在
if (!fs.existsSync(TASKS_FILE)) {
    fs.writeFileSync(TASKS_FILE, JSON.stringify([]));
}

// 确保 config.json 存在（默认 DeepSeek 配置）
const DEFAULT_CONFIG = {
    ai: {
        provider: 'deepseek',
        apiKey: '',
        model: 'deepseek-chat',
        apiBaseUrl: 'https://api.deepseek.com/v1'
    }
};
if (!fs.existsSync(CONFIG_FILE)) {
    fs.writeFileSync(CONFIG_FILE, JSON.stringify(DEFAULT_CONFIG, null, 2));
}

// 中间件
// CORS：仅允许同源和显式白名单（环境变量 CORS_ORIGINS，逗号分隔），避免任意网页跨域读写数据
const EXTRA_ORIGINS = (process.env.CORS_ORIGINS || '')
    .split(',')
    .map(s => s.trim())
    .filter(Boolean);

app.use(cors((req, cb) => {
    const origin = req.headers.origin;
    if (!origin) return cb(null, { origin: true });
    const self = [`http://${req.headers.host}`, `https://${req.headers.host}`];
    cb(null, { origin: self.includes(origin) || EXTRA_ORIGINS.includes(origin) });
}));
app.use(express.json());

// 只暴露前端页面所需文件，避免 data/（含 API Key）、android/ 等目录被直接下载
const PUBLIC_FILES = new Set(['任务管理系统.html', 'logo.png']);
app.get('/:file', (req, res, next) => {
    if (!PUBLIC_FILES.has(req.params.file)) return next();
    res.sendFile(path.join(__dirname, req.params.file));
});

// ─── 辅助函数 ───

function writeTasks(tasks) {
    const tempFile = TASKS_FILE + '.tmp';
    fs.writeFileSync(tempFile, JSON.stringify(tasks, null, 2));
    fs.renameSync(tempFile, TASKS_FILE);
}

function readConfig() {
    try {
        return JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8'));
    } catch {
        return JSON.parse(JSON.stringify(DEFAULT_CONFIG));
    }
}

function writeConfig(cfg) {
    const tempFile = CONFIG_FILE + '.tmp';
    fs.writeFileSync(tempFile, JSON.stringify(cfg, null, 2));
    fs.renameSync(tempFile, CONFIG_FILE);
}

// 用 Node 原生 https 调用 LLM API（避免新增依赖）
function callLLM(apiKey, apiBaseUrl, model, messages) {
    return new Promise((resolve, reject) => {
        const url = new URL(`${apiBaseUrl.replace(/\/+$/, '')}/chat/completions`);
        const payload = JSON.stringify({
            model,
            messages,
            temperature: 0.3
        });

        const options = {
            hostname: url.hostname,
            path: url.pathname + url.search,
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'Authorization': `Bearer ${apiKey}`,
                'Content-Length': Buffer.byteLength(payload)
            },
            timeout: 60000
        };

        const req = https.request(options, (res) => {
            let body = '';
            res.on('data', chunk => body += chunk);
            res.on('end', () => {
                try {
                    const data = JSON.parse(body);
                    if (res.statusCode !== 200) {
                        reject(new Error(data.error?.message || `API 错误 (${res.statusCode})`));
                        return;
                    }
                    resolve(data.choices?.[0]?.message?.content || '');
                } catch (e) {
                    reject(new Error('API 返回格式异常：' + body.slice(0, 200)));
                }
            });
        });

        req.on('error', reject);
        req.on('timeout', () => {
            req.destroy();
            reject(new Error('API 请求超时（60秒）'));
        });

        req.write(payload);
        req.end();
    });
}

// 从 LLM 返回文本中提取 JSON
function extractJSON(text) {
    if (!text) return null;
    // 先尝试直接解析
    try { return JSON.parse(text); } catch {}
    // 尝试剥离 markdown 代码块
    const m = text.match(/```(?:json)?\s*([\s\S]*?)```/i);
    if (m) {
        try { return JSON.parse(m[1].trim()); } catch {}
    }
    // 尝试截取第一个 [ ... ]
    const start = text.indexOf('[');
    const end = text.lastIndexOf(']');
    if (start !== -1 && end !== -1 && end > start) {
        try { return JSON.parse(text.slice(start, end + 1)); } catch {}
    }
    // 尝试截取第一个 { ... } 包裹数组
    const bStart = text.indexOf('{');
    const bEnd = text.lastIndexOf('}');
    if (bStart !== -1 && bEnd !== -1) {
        try {
            const obj = JSON.parse(text.slice(bStart, bEnd + 1));
            if (Array.isArray(obj)) return obj;
            if (obj.tasks && Array.isArray(obj.tasks)) return obj.tasks;
            return obj;
        } catch {}
    }
    return null;
}

// ─── AI 错误分类 + 友好提示 ───
function humanizeAIError(err) {
    let msg = (err && err.message) || String(err);
    const lower = msg.toLowerCase();

    // 1) 遮掉 API Key 片段（如 api key: ***asdf 或 sk-xxx）
    msg = msg.replace(/api\s*key[:：]?\s*\S+/gi, 'API Key');
    msg = msg.replace(/\bsk-[a-zA-Z0-9_-]+\b/gi, 'sk-***');

    // 2) 分类
    if (lower.includes('authentication') || lower.includes('invalid api') || lower.includes('unauthorized') || lower.includes('401')) {
        return { code: 'auth', message: 'API Key 无效或格式错误，请在「设置 → AI 设置」中重新填写正确的 API Key' };
    }
    if (lower.includes('billing') || lower.includes('quota') || lower.includes('insufficient') || lower.includes('余额') || lower.includes('429')) {
        return { code: 'quota', message: 'API 额度不足或请求过于频繁，请检查账户余额或稍后重试' };
    }
    if (lower.includes('timeout') || lower.includes('超时') || lower.includes('etimedout') || lower.includes('econnreset')) {
        return { code: 'network', message: '网络请求超时，请检查网络连接后重试' };
    }
    if (lower.includes('多模态') || lower.includes('vision') || lower.includes('image')) {
        return { code: 'vision', message: '当前模型不支持图片识别，请更换为多模态模型（如 deepseek-vision、gpt-4o、glm-4v）' };
    }
    if (lower.includes('overloaded') || lower.includes('503') || lower.includes('服务不可用')) {
        return { code: 'service', message: 'AI 服务暂时不可用，请稍后重试' };
    }
    if (lower.includes('format') || lower.includes('解析')) {
        return { code: 'format', message: 'AI 返回内容格式异常，请简化输入后重试' };
    }
    // 兜底
    return { code: 'unknown', message: `AI 服务异常：${msg}` };
}

// System prompt（通用，文本 / 图片场景共用）
function buildSystemPrompt() {
    const today = new Date().toISOString().slice(0, 10);
    return `你是一个中文任务管理助手。请将用户提供的内容解析为结构化的任务列表。

今天的日期是 ${today}。

## 输出要求
严格输出 JSON 数组，每个元素格式：
{
  "projectName": "项目或任务所属名称",
  "mainContent": "主任务内容，如有多条子项用换行 + 1、2、3... 编号形式",
  "startDate": "YYYY-MM-DD（文本中有明确开始日期时提取，否则留空字符串）",
  "endDate": "YYYY-MM-DD（文本中有明确截止/完成日期时提取，否则留空字符串）",
  "responsiblePerson": "负责人姓名（文本中明确提及才填，否则留空字符串）",
  "remark": "补充备注信息（可选，无则留空字符串）"
}

## 规则
1. 同属一个项目的多条工作内容，合并为一个任务，mainContent 内用编号拆分子项
2. 不同项目拆成多个独立任务
3. 日期从文本中提取，文本没提就留空，不要猜测
4. 人名从上下文识别，没有则留空
5. mainContent 保留原文关键信息，不要过度概括
6. 只输出 JSON，不要其他任何解释性文字或 markdown 标记`;
}

// 纯文本 Prompt
function buildPrompt(userText) {
    return [
        { role: 'system', content: buildSystemPrompt() },
        { role: 'user', content: `请解析以下文本为任务列表：\n\n${userText}` }
    ];
}

// 图片识别 Prompt（多模态 content 格式）
function buildVisionPrompt(imageDataUrl, extraText) {
    const content = [];
    content.push({ type: 'text', text: '请识别这张图片中的全部文字内容，并将其解析为结构化的任务列表。如果图片是手写笔记、聊天截图、会议纪要、工作计划表等，都要准确识别后按规则输出 JSON。' });
    content.push({ type: 'image_url', image_url: { url: imageDataUrl } });
    if (extraText && extraText.trim()) {
        content.push({ type: 'text', text: `以下是用户额外补充的说明文字，请与图片内容一并解析：\n\n${extraText.trim()}` });
    }
    return [
        { role: 'system', content: buildSystemPrompt() },
        { role: 'user', content }
    ];
}

// ─── APP 安装包下载 ───

app.get('/api/app/download', (req, res) => {
    let packages = [];
    try {
        packages = fs.readdirSync(__dirname)
            .filter(name => /^TaskManager-.+\.apk$/.test(name))
            .map(name => ({ name, time: fs.statSync(path.join(__dirname, name)).mtimeMs }))
            .sort((a, b) => b.time - a.time);
    } catch (e) {
        return res.status(500).send('读取安装包失败');
    }
    if (!packages.length) {
        return res.status(404).send('未找到 APP 安装包');
    }
    res.download(path.join(__dirname, packages[0].name), packages[0].name);
});

// ─── 配置 API ───

app.get('/api/config', (req, res) => {
    const cfg = readConfig();
    // 回传时遮掉 API Key，只告诉前端是否已配置
    res.json({
        ai: {
            provider: cfg.ai?.provider || 'deepseek',
            model: cfg.ai?.model || 'deepseek-chat',
            apiBaseUrl: cfg.ai?.apiBaseUrl || 'https://api.deepseek.com/v1',
            apiKeyConfigured: !!(cfg.ai?.apiKey)
        }
    });
});

app.post('/api/config', (req, res) => {
    const cfg = readConfig();
    if (req.body.ai) {
        cfg.ai = { ...cfg.ai, ...req.body.ai };
    }
    writeConfig(cfg);
    res.json({ ok: true });
});

// ─── 任务 CRUD ───

app.get('/api/tasks', (req, res) => {
    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    res.json(tasks);
});

app.post('/api/tasks', (req, res) => {
    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    const newTask = {
        id: Date.now().toString(),
        ...req.body
    };
    tasks.push(newTask);
    writeTasks(tasks);
    res.status(201).json(newTask);
});

app.put('/api/tasks/:id', (req, res) => {
    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    const taskIndex = tasks.findIndex(task => task.id === req.params.id);
    if (taskIndex === -1) return res.status(404).json({ message: 'Task not found' });
    tasks[taskIndex] = { ...tasks[taskIndex], ...req.body };
    writeTasks(tasks);
    res.json(tasks[taskIndex]);
});

app.delete('/api/tasks/:id', (req, res) => {
    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    const filteredTasks = tasks.filter(task => task.id !== req.params.id);
    if (filteredTasks.length === tasks.length) {
        return res.status(404).json({ message: 'Task not found' });
    }
    writeTasks(filteredTasks);
    res.json({ message: 'Task deleted successfully' });
});

app.put('/api/tasks/:id/status', (req, res) => {
    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    const taskIndex = tasks.findIndex(task => task.id === req.params.id);
    if (taskIndex === -1) return res.status(404).json({ message: 'Task not found' });
    const task = tasks[taskIndex];
    switch (task.status) {
        case 'not-started': task.status = 'in-progress'; break;
        case 'in-progress': task.status = 'completed'; break;
        case 'completed': task.status = 'not-started'; break;
    }
    writeTasks(tasks);
    res.json(task);
});

// ─── AI 解析任务 ───

app.post('/api/ai/parse', async (req, res) => {
    try {
        const { text } = req.body;
        if (!text || !text.trim()) {
            return res.status(400).json({ message: '请输入要解析的文本' });
        }

        const cfg = readConfig();
        if (!cfg.ai?.apiKey) {
            return res.status(400).json({ message: '尚未配置 AI API Key，请在设置中填写' });
        }

        const messages = buildPrompt(text.trim());
        const raw = await callLLM(cfg.ai.apiKey, cfg.ai.apiBaseUrl, cfg.ai.model, messages);
        const parsed = extractJSON(raw);

        if (!parsed) {
            return res.status(422).json({
                message: 'AI 返回内容无法解析为结构化数据',
                rawPreview: raw.slice(0, 300)
            });
        }

        // 归一化：确保是数组，字段齐全
        let list = Array.isArray(parsed) ? parsed : [parsed];
        list = list.map((t, i) => ({
            projectName: String(t.projectName || t.project || '').trim(),
            mainContent: String(t.mainContent || t.content || t.description || '').trim(),
            startDate: String(t.startDate || '').trim(),
            endDate: String(t.endDate || t.deadline || '').trim(),
            responsiblePerson: String(t.responsiblePerson || t.person || t.owner || '').trim(),
            remark: String(t.remark || t.note || '').trim(),
            status: 'not-started',
            completedItems: []
        })).filter(t => t.projectName || t.mainContent); // 过滤空项

        res.json({ tasks: list });
    } catch (err) {
        console.error('AI parse error:', err.message);
        const friendly = humanizeAIError(err);
        res.status(500).json({ code: friendly.code, message: friendly.message });
    }
});

// ─── AI 图片识别解析 ───

app.post('/api/ai/parse-image', async (req, res) => {
    try {
        const { image, text } = req.body;
        if (!image || typeof image !== 'string' || !image.startsWith('data:image/')) {
            return res.status(400).json({ message: '请上传有效的图片' });
        }
        if (image.length > 8 * 1024 * 1024) {
            return res.status(400).json({ message: '图片过大（超过 8MB），请压缩后再试' });
        }

        const cfg = readConfig();
        if (!cfg.ai?.apiKey) {
            return res.status(400).json({ message: '尚未配置 AI API Key，请在设置中填写' });
        }

        const messages = buildVisionPrompt(image, text);
        const raw = await callLLM(cfg.ai.apiKey, cfg.ai.apiBaseUrl, cfg.ai.model, messages);
        const parsed = extractJSON(raw);

        if (!parsed) {
            return res.status(422).json({
                message: 'AI 未能识别出可解析的任务数据，请尝试更清晰的图片',
                rawPreview: (raw || '').slice(0, 300)
            });
        }

        let list = Array.isArray(parsed) ? parsed : [parsed];
        list = list.map(t => ({
            projectName: String(t.projectName || t.project || '').trim(),
            mainContent: String(t.mainContent || t.content || t.description || '').trim(),
            startDate: String(t.startDate || '').trim(),
            endDate: String(t.endDate || t.deadline || '').trim(),
            responsiblePerson: String(t.responsiblePerson || t.person || t.owner || '').trim(),
            remark: String(t.remark || t.note || '').trim(),
            status: 'not-started',
            completedItems: []
        })).filter(t => t.projectName || t.mainContent);

        res.json({ tasks: list });
    } catch (err) {
        console.error('AI vision parse error:', err.message);
        const friendly = humanizeAIError(err);
        res.status(500).json({ code: friendly.code, message: friendly.message });
    }
});

// ─── 批量导入任务 ───

app.post('/api/ai/import', (req, res) => {
    const items = req.body.tasks;
    if (!Array.isArray(items) || items.length === 0) {
        return res.status(400).json({ message: '没有可导入的任务' });
    }

    const tasks = JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'));
    const now = Date.now();
    const newTasks = items.map((item, i) => ({
        id: (now + i).toString(),
        projectName: item.projectName || '',
        mainContent: item.mainContent || '',
        startDate: item.startDate || '',
        endDate: item.endDate || '',
        responsiblePerson: item.responsiblePerson || '',
        remark: item.remark || '',
        status: item.status || 'not-started',
        completedItems: item.completedItems || []
    }));

    tasks.push(...newTasks);
    writeTasks(tasks);
    res.status(201).json({ count: newTasks.length, tasks: newTasks });
});

// ─── 路由 ───

app.get('/', (req, res) => {
    res.redirect('/任务管理系统.html');
});

app.listen(PORT, () => {
    console.log(`Server is running on port ${PORT}`);
});
