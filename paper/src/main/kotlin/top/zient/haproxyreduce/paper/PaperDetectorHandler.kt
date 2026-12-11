package top.zient.haproxyreduce.paper

import org.slf4j.Logger
import top.zient.haproxyreduce.common.Config
import top.zient.haproxyreduce.common.HAProxyDetector

class PaperDetectorHandler(logger: Logger, configProvider: () -> Config) :
    HAProxyDetector(logger, configProvider, { PaperConnectionLogger(logger, configProvider) })
