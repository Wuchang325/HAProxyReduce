package top.zient.haproxyreduce.velocity

import org.slf4j.Logger
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.HAProxyDetector

class HAProxyDetectorHandler(logger: Logger, configProvider: () -> Config) :
    HAProxyDetector(logger, configProvider, { HAProxyConnectionLogger(logger, configProvider) })
