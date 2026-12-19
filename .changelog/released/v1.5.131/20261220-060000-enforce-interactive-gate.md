<!-- pr: feat/enforce-interactive-gate -->

- TerminalExec（一次性执行）在启动前判定交互式命令并直接拒绝：裸解释器（python3 / node 等）、裸 shell、全屏终端程序（vim / less / man / top）、跟随输出（tail -f）、终端登录与交互式 ssh
- 宿主 shell（ShellExecute）走同一个判定，规则只有一处
- 拒绝原因带改法（带脚本或代码实参、`tail -n`、改走会话 TerminalCreate → TerminalWrite）；此前这类命令照样启动，空等到超时才被杀
- 带脚本或 `-c` 的解释器、`top -b` 批模式、带远程命令的 ssh、`--with-token` 等非交互写法不受影响；判定在审批门之前，不会先向用户弹确认
