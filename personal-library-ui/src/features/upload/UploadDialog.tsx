import { Alert, Button, FileInput, Group, Modal, Progress, Stack, Text } from '@mantine/core'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../../api/client'
import { uploadErrorMessage } from './uploadMessages'

interface UploadDialogProps {
  opened: boolean
  onClose: () => void
}

export function UploadDialog({ opened, onClose }: UploadDialogProps) {
  const queryClient = useQueryClient()
  const [file, setFile] = useState<File | null>(null)
  const [progress, setProgress] = useState(0)

  const upload = useMutation({
    mutationFn: (selected: File) => api.uploadBook(selected, setProgress),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['books'] })
    },
  })

  function close() {
    if (upload.isPending) return
    setFile(null)
    setProgress(0)
    upload.reset()
    onClose()
  }

  return (
    <Modal opened={opened} onClose={close} title="Add a book" transitionProps={{ duration: 0 }}>
      <Stack>
        {upload.isSuccess ? (
          <>
            <Alert color="green" title="Book added" data-testid="upload-success">
              {upload.data.originalFilename} ({upload.data.pageCount} pages) is now in your library.
            </Alert>
            <Group justify="flex-end">
              <Button onClick={close}>Close</Button>
            </Group>
          </>
        ) : (
          <>
            <FileInput
              label="PDF file"
              placeholder="Choose a PDF"
              accept="application/pdf"
              value={file}
              onChange={(selected) => {
                setFile(selected)
                upload.reset()
              }}
              disabled={upload.isPending}
            />
            <Text size="xs" c="dimmed">
              PDF only, up to 2,000 pages and 200 MiB.
            </Text>
            {upload.isPending && (
              <Progress value={Math.round(progress * 100)} aria-label="Upload progress" animated />
            )}
            {upload.isError && (
              <Alert color="red" title="The book was not added" data-testid="upload-error">
                {uploadErrorMessage(upload.error)}
              </Alert>
            )}
            <Group justify="flex-end">
              <Button variant="default" onClick={close} disabled={upload.isPending}>
                Cancel
              </Button>
              <Button
                disabled={file === null}
                loading={upload.isPending}
                onClick={() => file && upload.mutate(file)}
              >
                Upload
              </Button>
            </Group>
          </>
        )}
      </Stack>
    </Modal>
  )
}
