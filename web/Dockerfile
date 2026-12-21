# 前端静态站镜像（nginx）
FROM node:20-alpine AS build
WORKDIR /src
COPY package*.json ./
RUN npm ci --no-audit --no-fund
COPY index.html tsconfig.json vite.config.ts ./
COPY public public
COPY src src
RUN npm run build

FROM nginx:1.27-alpine
ENV JAVA_API_UPSTREAM=http://java-app:8080
ENV NGINX_CLIENT_MAX_BODY_SIZE=18m
# 官方镜像会自动用 envsubst 渲染 /etc/nginx/templates/*.template
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
