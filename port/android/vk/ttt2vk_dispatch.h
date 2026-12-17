// r49: the native renderer's Vulkan entry points, loaded at run time (generated from ttt2vk.cpp's calls).
// Either the phone's libvulkan.so or a custom driver (Turnip and others) through libadrenotools - the driver the
// player imported in the launcher (OPTIONS > TOOLS > GPU DRIVER). No prototype is linked: every vk* call in
// ttt2vk.cpp goes through the pointers below (macros), file-local so no other library binds to them.
#pragma once
#define VK_NO_PROTOTYPES
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>

#define TTT2_VK_GLOBAL_FUNCS(X) \
    X(vkCreateInstance) \
    X(vkEnumerateInstanceExtensionProperties) \
    X(vkEnumerateInstanceVersion)

#define TTT2_VK_FUNCS(X) \
    X(vkAcquireNextImageKHR) \
    X(vkAllocateCommandBuffers) \
    X(vkAllocateDescriptorSets) \
    X(vkAllocateMemory) \
    X(vkBeginCommandBuffer) \
    X(vkBindBufferMemory) \
    X(vkBindImageMemory) \
    X(vkCmdBeginRenderPass) \
    X(vkCmdBindDescriptorSets) \
    X(vkCmdBindIndexBuffer) \
    X(vkCmdBindPipeline) \
    X(vkCmdBindVertexBuffers) \
    X(vkCmdBlitImage) \
    X(vkCmdClearAttachments) \
    X(vkCmdClearColorImage) \
    X(vkCmdClearDepthStencilImage) \
    X(vkCmdCopyBuffer) \
    X(vkCmdCopyBufferToImage) \
    X(vkCmdCopyImage) \
    X(vkCmdCopyImageToBuffer) \
    X(vkCmdDraw) \
    X(vkCmdDrawIndexed) \
    X(vkCmdEndRenderPass) \
    X(vkCmdFillBuffer) \
    X(vkCmdPipelineBarrier) \
    X(vkCmdResetQueryPool) \
    X(vkCmdSetBlendConstants) \
    X(vkCmdSetScissor) \
    X(vkCmdSetStencilReference) \
    X(vkCmdSetViewport) \
    X(vkCmdWriteTimestamp) \
    X(vkCreateAndroidSurfaceKHR) \
    X(vkCreateBuffer) \
    X(vkCreateBufferView) \
    X(vkCreateCommandPool) \
    X(vkCreateDescriptorPool) \
    X(vkCreateDescriptorSetLayout) \
    X(vkCreateDevice) \
    X(vkCreateFence) \
    X(vkCreateFramebuffer) \
    X(vkCreateGraphicsPipelines) \
    X(vkCreateImage) \
    X(vkCreateImageView) \
    X(vkCreatePipelineCache) \
    X(vkCreatePipelineLayout) \
    X(vkCreateQueryPool) \
    X(vkCreateRenderPass) \
    X(vkCreateSampler) \
    X(vkCreateSemaphore) \
    X(vkCreateShaderModule) \
    X(vkCreateSwapchainKHR) \
    X(vkDestroyBuffer) \
    X(vkDestroyBufferView) \
    X(vkDestroyFence) \
    X(vkDestroyFramebuffer) \
    X(vkDestroyImage) \
    X(vkDestroyImageView) \
    X(vkDestroySampler) \
    X(vkDestroySemaphore) \
    X(vkDestroyShaderModule) \
    X(vkDestroySurfaceKHR) \
    X(vkDestroySwapchainKHR) \
    X(vkDeviceWaitIdle) \
    X(vkEndCommandBuffer) \
    X(vkEnumerateDeviceExtensionProperties) \
    X(vkEnumeratePhysicalDevices) \
    X(vkFreeCommandBuffers) \
    X(vkFreeMemory) \
    X(vkGetBufferMemoryRequirements) \
    X(vkGetDeviceProcAddr) \
    X(vkGetDeviceQueue) \
    X(vkGetFenceStatus) \
    X(vkGetImageMemoryRequirements) \
    X(vkGetPhysicalDeviceFeatures) \
    X(vkGetPhysicalDeviceFormatProperties) \
    X(vkGetPhysicalDeviceMemoryProperties) \
    X(vkGetPhysicalDeviceProperties) \
    X(vkGetPhysicalDeviceQueueFamilyProperties) \
    X(vkGetPhysicalDeviceSurfaceCapabilitiesKHR) \
    X(vkGetPhysicalDeviceSurfaceFormatsKHR) \
    X(vkGetPhysicalDeviceSurfacePresentModesKHR) \
    X(vkGetPhysicalDeviceSurfaceSupportKHR) \
    X(vkGetPipelineCacheData) \
    X(vkGetQueryPoolResults) \
    X(vkGetSwapchainImagesKHR) \
    X(vkInvalidateMappedMemoryRanges) \
    X(vkMapMemory) \
    X(vkQueuePresentKHR) \
    X(vkQueueSubmit) \
    X(vkQueueWaitIdle) \
    X(vkResetCommandBuffer) \
    X(vkResetDescriptorPool) \
    X(vkResetFences) \
    X(vkUpdateDescriptorSets) \
    X(vkWaitForFences)

static PFN_vkGetInstanceProcAddr p_vkGetInstanceProcAddr = nullptr;
#define TTT2_VK_DECL(f) static PFN_##f p_##f = nullptr;
TTT2_VK_GLOBAL_FUNCS(TTT2_VK_DECL)
TTT2_VK_FUNCS(TTT2_VK_DECL)
#undef TTT2_VK_DECL

#define vkGetInstanceProcAddr p_vkGetInstanceProcAddr
#define vkAcquireNextImageKHR p_vkAcquireNextImageKHR
#define vkAllocateCommandBuffers p_vkAllocateCommandBuffers
#define vkAllocateDescriptorSets p_vkAllocateDescriptorSets
#define vkAllocateMemory p_vkAllocateMemory
#define vkBeginCommandBuffer p_vkBeginCommandBuffer
#define vkBindBufferMemory p_vkBindBufferMemory
#define vkBindImageMemory p_vkBindImageMemory
#define vkCmdBeginRenderPass p_vkCmdBeginRenderPass
#define vkCmdBindDescriptorSets p_vkCmdBindDescriptorSets
#define vkCmdBindIndexBuffer p_vkCmdBindIndexBuffer
#define vkCmdBindPipeline p_vkCmdBindPipeline
#define vkCmdBindVertexBuffers p_vkCmdBindVertexBuffers
#define vkCmdBlitImage p_vkCmdBlitImage
#define vkCmdClearAttachments p_vkCmdClearAttachments
#define vkCmdClearColorImage p_vkCmdClearColorImage
#define vkCmdClearDepthStencilImage p_vkCmdClearDepthStencilImage
#define vkCmdCopyBuffer p_vkCmdCopyBuffer
#define vkCmdCopyBufferToImage p_vkCmdCopyBufferToImage
#define vkCmdCopyImage p_vkCmdCopyImage
#define vkCmdCopyImageToBuffer p_vkCmdCopyImageToBuffer
#define vkCmdDraw p_vkCmdDraw
#define vkCmdDrawIndexed p_vkCmdDrawIndexed
#define vkCmdEndRenderPass p_vkCmdEndRenderPass
#define vkCmdFillBuffer p_vkCmdFillBuffer
#define vkCmdPipelineBarrier p_vkCmdPipelineBarrier
#define vkCmdResetQueryPool p_vkCmdResetQueryPool
#define vkCmdSetBlendConstants p_vkCmdSetBlendConstants
#define vkCmdSetScissor p_vkCmdSetScissor
#define vkCmdSetStencilReference p_vkCmdSetStencilReference
#define vkCmdSetViewport p_vkCmdSetViewport
#define vkCmdWriteTimestamp p_vkCmdWriteTimestamp
#define vkCreateAndroidSurfaceKHR p_vkCreateAndroidSurfaceKHR
#define vkCreateBuffer p_vkCreateBuffer
#define vkCreateBufferView p_vkCreateBufferView
#define vkCreateCommandPool p_vkCreateCommandPool
#define vkCreateDescriptorPool p_vkCreateDescriptorPool
#define vkCreateDescriptorSetLayout p_vkCreateDescriptorSetLayout
#define vkCreateDevice p_vkCreateDevice
#define vkCreateFence p_vkCreateFence
#define vkCreateFramebuffer p_vkCreateFramebuffer
#define vkCreateGraphicsPipelines p_vkCreateGraphicsPipelines
#define vkCreateImage p_vkCreateImage
#define vkCreateImageView p_vkCreateImageView
#define vkCreateInstance p_vkCreateInstance
#define vkCreatePipelineCache p_vkCreatePipelineCache
#define vkCreatePipelineLayout p_vkCreatePipelineLayout
#define vkCreateQueryPool p_vkCreateQueryPool
#define vkCreateRenderPass p_vkCreateRenderPass
#define vkCreateSampler p_vkCreateSampler
#define vkCreateSemaphore p_vkCreateSemaphore
#define vkCreateShaderModule p_vkCreateShaderModule
#define vkCreateSwapchainKHR p_vkCreateSwapchainKHR
#define vkDestroyBuffer p_vkDestroyBuffer
#define vkDestroyBufferView p_vkDestroyBufferView
#define vkDestroyFence p_vkDestroyFence
#define vkDestroyFramebuffer p_vkDestroyFramebuffer
#define vkDestroyImage p_vkDestroyImage
#define vkDestroyImageView p_vkDestroyImageView
#define vkDestroySampler p_vkDestroySampler
#define vkDestroySemaphore p_vkDestroySemaphore
#define vkDestroyShaderModule p_vkDestroyShaderModule
#define vkDestroySurfaceKHR p_vkDestroySurfaceKHR
#define vkDestroySwapchainKHR p_vkDestroySwapchainKHR
#define vkDeviceWaitIdle p_vkDeviceWaitIdle
#define vkEndCommandBuffer p_vkEndCommandBuffer
#define vkEnumerateDeviceExtensionProperties p_vkEnumerateDeviceExtensionProperties
#define vkEnumerateInstanceExtensionProperties p_vkEnumerateInstanceExtensionProperties
#define vkEnumerateInstanceVersion p_vkEnumerateInstanceVersion
#define vkEnumeratePhysicalDevices p_vkEnumeratePhysicalDevices
#define vkFreeCommandBuffers p_vkFreeCommandBuffers
#define vkFreeMemory p_vkFreeMemory
#define vkGetBufferMemoryRequirements p_vkGetBufferMemoryRequirements
#define vkGetDeviceProcAddr p_vkGetDeviceProcAddr
#define vkGetDeviceQueue p_vkGetDeviceQueue
#define vkGetFenceStatus p_vkGetFenceStatus
#define vkGetImageMemoryRequirements p_vkGetImageMemoryRequirements
#define vkGetPhysicalDeviceFeatures p_vkGetPhysicalDeviceFeatures
#define vkGetPhysicalDeviceFormatProperties p_vkGetPhysicalDeviceFormatProperties
#define vkGetPhysicalDeviceMemoryProperties p_vkGetPhysicalDeviceMemoryProperties
#define vkGetPhysicalDeviceProperties p_vkGetPhysicalDeviceProperties
#define vkGetPhysicalDeviceQueueFamilyProperties p_vkGetPhysicalDeviceQueueFamilyProperties
#define vkGetPhysicalDeviceSurfaceCapabilitiesKHR p_vkGetPhysicalDeviceSurfaceCapabilitiesKHR
#define vkGetPhysicalDeviceSurfaceFormatsKHR p_vkGetPhysicalDeviceSurfaceFormatsKHR
#define vkGetPhysicalDeviceSurfacePresentModesKHR p_vkGetPhysicalDeviceSurfacePresentModesKHR
#define vkGetPhysicalDeviceSurfaceSupportKHR p_vkGetPhysicalDeviceSurfaceSupportKHR
#define vkGetPipelineCacheData p_vkGetPipelineCacheData
#define vkGetQueryPoolResults p_vkGetQueryPoolResults
#define vkGetSwapchainImagesKHR p_vkGetSwapchainImagesKHR
#define vkInvalidateMappedMemoryRanges p_vkInvalidateMappedMemoryRanges
#define vkMapMemory p_vkMapMemory
#define vkQueuePresentKHR p_vkQueuePresentKHR
#define vkQueueSubmit p_vkQueueSubmit
#define vkQueueWaitIdle p_vkQueueWaitIdle
#define vkResetCommandBuffer p_vkResetCommandBuffer
#define vkResetDescriptorPool p_vkResetDescriptorPool
#define vkResetFences p_vkResetFences
#define vkUpdateDescriptorSets p_vkUpdateDescriptorSets
#define vkWaitForFences p_vkWaitForFences
