<!-- pr: fix/askuserchoice-timeout -->

- Agent 向用户提问（AskUserChoice）在超时或被跳过时，不再回填成一句可以继续的提示，而是如实告知「没有拿到答案」，并要求 Agent 不要替用户选择
- 与 AskUser 此前的修正对齐：沉默不等于默许

