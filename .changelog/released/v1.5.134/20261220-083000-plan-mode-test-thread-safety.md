<!-- pr: fix/plan-mode-test-thread-safety -->

- PlanModeHumanControlTest 改用线程安全的事件表：收集协程在别的线程追加、测试线程同时遍历，普通列表在 CI 高负载时会抛 ConcurrentModificationException（main 合并后的 CI 实录）；仅测试代码，不影响运行时行为
