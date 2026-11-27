FROM node:18-alpine

# 时区数据（配合 TZ=Asia/Shanghai）
RUN apk add --no-cache tzdata

WORKDIR /app

ENV NODE_ENV=production \
    TZ=Asia/Shanghai

# 先只拷贝依赖清单，利用构建缓存（依赖源为 npmmirror，国内可用）
COPY package.json package-lock.json ./
RUN npm ci --omit=dev && npm cache clean --force

# 再拷贝应用文件（node_modules / data 由 .dockerignore 排除）
COPY . .

# 暴露端口9090
EXPOSE 9090

# 启动应用
CMD ["npm", "start"]
