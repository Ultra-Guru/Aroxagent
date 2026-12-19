<!-- pr: enforce-read-before-edit -->

- 编码模式的「先读后改」改为代码强制：没有用 CodeRead 读过、或读完后被其它途径改过的文件，CodeEdit 与 CodeWrite 覆盖会被拒绝，并提示先读再改
- 刚由 CodeWrite / CodeEdit 写出的文件可以直接继续修改；新建文件不受影响
- 此前这条规则只写在提示词里靠模型自觉遵守

