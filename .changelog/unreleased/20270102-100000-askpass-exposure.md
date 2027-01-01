<!-- pr: app-askpass-exposure -->

- 安全：git 凭据脚本改为精确比对提示串里的主机名——`https://evil.example/github.com/x`、`https://github.com@evil.example` 这类"路径或用户名里带 github.com"的 URL 不再能拿走 GitHub PAT
- 安全：GitHub askpass 脚本只对 git / gh 命令签发——此前每条 Ubuntu 命令（ls、npm、python…）都会在沙箱 /tmp 留下一个含 PAT 的文件，直到 30 分钟后才被清扫
