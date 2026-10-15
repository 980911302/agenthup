package com.ruoyi.system.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AiAppProperties;
import com.ruoyi.system.domain.AiAppTemplate;
import com.ruoyi.system.mapper.AiAppTemplateMapper;

/**
 * 模版管理语义(不依赖数据库):包落盘路径、单默认约束、编码不可变、
 * 停用清默认、软删后同码复活、删除不删包。
 */
class AiAppTemplateServiceImplTest
{
    private Path tempDir;
    private AiAppTemplateMapper mapper;
    private AiAppTemplateServiceImpl service;

    @BeforeEach
    void setUp(@TempDir Path tempDir)
    {
        this.tempDir = tempDir;
        mapper = mock(AiAppTemplateMapper.class);
        AiAppProperties properties = new AiAppProperties();
        properties.setTemplateRoot(tempDir.toString());
        service = new AiAppTemplateServiceImpl();
        ReflectionTestUtils.setField(service, "aiAppTemplateMapper", mapper);
        ReflectionTestUtils.setField(service, "aiAppProperties", properties);
    }

    @Test
    void createParsesPackageWritesFileAndClearsOtherDefaults() throws Exception
    {
        byte[] zip = templateZip("html-app", "1.0.0");
        when(mapper.selectAiAppTemplateByCodeIncludeDeleted("html-app")).thenReturn(null);
        mockInsertAssignsId(42L);

        AiAppTemplate input = new AiAppTemplate();
        input.setDescription("我的模版");
        input.setIsDefault("1");
        service.createAiAppTemplate(input, zipFile(zip), "admin");

        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).insertAiAppTemplate(captor.capture());
        AiAppTemplate row = captor.getValue();
        assertEquals("html-app", row.getTemplateCode());
        assertEquals("1.0.0", row.getVersion());
        assertEquals("测试模版", row.getTemplateName());
        assertEquals("我的模版", row.getDescription());
        assertEquals("1", row.getIsDefault());
        assertEquals((long) zip.length, row.getFileSize());
        assertArrayEquals(zip, Files.readAllBytes(tempDir.resolve("42").resolve("package.zip")));
        verify(mapper).clearDefaultExcept(42L);
    }

    @Test
    void createRejectsDuplicateCode() throws Exception
    {
        AiAppTemplate existing = new AiAppTemplate();
        existing.setTemplateId(7L);
        existing.setDelFlag("0");
        when(mapper.selectAiAppTemplateByCodeIncludeDeleted("html-app")).thenReturn(existing);

        ServiceException e = assertThrows(ServiceException.class, () ->
                service.createAiAppTemplate(new AiAppTemplate(), zipFile(templateZip("html-app", "1.0.0")), "admin"));
        assertTrue(e.getMessage().contains("已存在"), e.getMessage());
        verify(mapper, never()).insertAiAppTemplate(any());
    }

    @Test
    void createReactivatesSoftDeletedRow() throws Exception
    {
        byte[] zip = templateZip("html-app", "1.1.0");
        AiAppTemplate softDeleted = new AiAppTemplate();
        softDeleted.setTemplateId(7L);
        softDeleted.setDelFlag("2");
        when(mapper.selectAiAppTemplateByCodeIncludeDeleted("html-app")).thenReturn(softDeleted);

        service.createAiAppTemplate(new AiAppTemplate(), zipFile(zip), "admin");

        verify(mapper, never()).insertAiAppTemplate(any());
        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).reactivateAiAppTemplate(captor.capture());
        assertEquals(7L, captor.getValue().getTemplateId());
        assertArrayEquals(zip, Files.readAllBytes(tempDir.resolve("7").resolve("package.zip")));
    }

    @Test
    void createDisablesDefaultWhenStatusOff() throws Exception
    {
        when(mapper.selectAiAppTemplateByCodeIncludeDeleted("html-app")).thenReturn(null);
        mockInsertAssignsId(42L);

        AiAppTemplate input = new AiAppTemplate();
        input.setStatus("1");
        input.setIsDefault("1");
        service.createAiAppTemplate(input, zipFile(templateZip("html-app", "1.0.0")), "admin");

        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).insertAiAppTemplate(captor.capture());
        assertEquals("1", captor.getValue().getStatus());
        assertEquals("0", captor.getValue().getIsDefault());
        verify(mapper, never()).clearDefaultExcept(anyLong());
    }

    @Test
    void updateOnlyTouchesEditableFields() throws Exception
    {
        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));

        AiAppTemplate input = new AiAppTemplate();
        input.setTemplateId(5L);
        input.setTemplateName("新名字");
        input.setDescription("新描述");
        input.setIsDefault("1");
        service.updateAiAppTemplate(input, "admin");

        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).updateAiAppTemplate(captor.capture());
        AiAppTemplate row = captor.getValue();
        assertEquals("新名字", row.getTemplateName());
        assertEquals("新描述", row.getDescription());
        assertEquals("1", row.getIsDefault());
        // 包相关字段不参与编辑更新
        assertNull(row.getVersion());
        assertNull(row.getManifest());
        assertNull(row.getFileMd5());
        verify(mapper).clearDefaultExcept(5L);
    }

    @Test
    void replacePackageRejectsCodeChange() throws Exception
    {
        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));

        ServiceException e = assertThrows(ServiceException.class, () ->
                service.replacePackage(5L, zipFile(templateZip("other-app", "1.0.0")), "admin"));
        assertTrue(e.getMessage().contains("不一致"), e.getMessage());
        verify(mapper, never()).updateAiAppTemplate(any());
    }

    @Test
    void replacePackageUpdatesMetadataAndFile() throws Exception
    {
        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));
        byte[] zip = templateZip("html-app", "1.2.0");

        service.replacePackage(5L, zipFile(zip), "admin");

        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).updateAiAppTemplate(captor.capture());
        assertEquals("1.2.0", captor.getValue().getVersion());
        assertArrayEquals(zip, Files.readAllBytes(tempDir.resolve("5").resolve("package.zip")));
    }

    @Test
    void disableClearsDefault() throws Exception
    {
        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));

        service.updateAiAppTemplateStatus(5L, "1", "admin");

        ArgumentCaptor<AiAppTemplate> captor = ArgumentCaptor.forClass(AiAppTemplate.class);
        verify(mapper).updateAiAppTemplate(captor.capture());
        assertEquals("1", captor.getValue().getStatus());
        assertEquals("0", captor.getValue().getIsDefault());
    }

    @Test
    void deleteRequiresExistingRows()
    {
        when(mapper.selectAiAppTemplateById(9L)).thenReturn(null);
        assertThrows(ServiceException.class, () -> service.deleteAiAppTemplateByIds(new Long[]{9L}));
        verify(mapper, never()).deleteAiAppTemplateByIds(any());

        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));
        service.deleteAiAppTemplateByIds(new Long[]{5L});
        verify(mapper).deleteAiAppTemplateByIds(new Long[]{5L});
    }

    @Test
    void readPackageRejectsMissingFile()
    {
        when(mapper.selectAiAppTemplateById(5L)).thenReturn(currentTemplate(5L));
        assertThrows(ServiceException.class, () -> service.readPackage(5L));
    }

    // ==================== 辅助 ====================

    private void mockInsertAssignsId(long templateId)
    {
        doAnswer(invocation -> {
            AiAppTemplate row = invocation.getArgument(0);
            row.setTemplateId(templateId);
            return 1;
        }).when(mapper).insertAiAppTemplate(any());
    }

    private static AiAppTemplate currentTemplate(Long templateId)
    {
        AiAppTemplate current = new AiAppTemplate();
        current.setTemplateId(templateId);
        current.setTemplateCode("html-app");
        current.setTemplateName("测试模版");
        current.setVersion("1.0.0");
        current.setStatus("0");
        current.setIsDefault("0");
        return current;
    }

    private static MockMultipartFile zipFile(byte[] content)
    {
        return new MockMultipartFile("file", "tpl.zip", "application/zip", content);
    }

    private static byte[] templateZip(String code, String version) throws IOException
    {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("agenthub.template.json",
                "{\"code\":\"" + code + "\",\"name\":\"测试模版\",\"version\":\"" + version + "\"}");
        entries.put("index.html", "<html></html>");
        entries.put("AGENTS.md", "# 约定");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8))
        {
            for (Map.Entry<String, String> entry : entries.entrySet())
            {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
